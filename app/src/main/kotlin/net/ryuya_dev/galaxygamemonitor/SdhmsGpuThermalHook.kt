package net.ryuya_dev.galaxygamemonitor

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.util.Log
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.EnumMap
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** ゲームシナリオ中も SDHMS 標準の温度制御（GPU / CPU / NPU）をスタックに残すフック。 */
internal class SdhmsGpuThermalHook(private val module: XposedModule, private val loader: ClassLoader) {
    private val stackType = loader.loadClass("j5.q3")
    private val limiterType = loader.loadClass("j5.z")
    private val temporaryType = loader.loadClass("j5.z4")
    private val scenarioType = loader.loadClass("j5.r4")
    private val baseType = loader.loadClass("j5.d4")
    private val managerType = loader.loadClass("j5.m4")
    private val limitsType = loader.loadClass("j5.o3")
    private val valuesType = loader.loadClass("j5.t4")
    private val limits = limitsType.checkedField("I", limitsType)
    private val getLimit = limitsType.getMethod("b0", String::class.java)
    private val add = stackType.getDeclaredMethod("c", limiterType).apply { isAccessible = true }
    private val remove = stackType.getDeclaredMethod("e", limiterType).apply { isAccessible = true }
    private val monitor = stackType.checkedField("b", Any::class.java)
    private val stacks = stackType.checkedField("a", HashMap::class.java)
    private val limiterName = limiterType.checkedField("c", String::class.java)
    private val limiterScenario = limiterType.checkedField("g", loader.loadClass("j5.a"))
    private val releaseValues = temporaryType.checkedField("m", IntArray::class.java)
    private val temporary = temporaryType.checkedField("q", Boolean::class.javaPrimitiveType!!)
    private val scenarioName = scenarioType.getMethod("e")
    private val scenarioActive = scenarioType.getMethod("g")
    private val manager = managerType.getDeclaredMethod("o")
    private val initialize = managerType.getDeclaredMethod("v", Context::class.java, Handler::class.java)
    private val managerContext = managerType.checkedField("a", Context::class.java)
    private val handlerField = managerType.checkedField("b", Handler::class.java)
    private val stackField = managerType.checkedField("c", stackType)

    /** 各ドメイン（GPU / CPU / NPU）の SDHMS リミッターリフレクション定義。 */
    private class DomainSpec(
        val domain: ThermalDomain,
        val hookId: String,
        val limitType: Class<*>,
        val applyLimit: Method,
        val maximumHeld: Field,
        val requestedValue: Method,
        val normalizeValue: (Int) -> Int?,
        val expectedDvfsType: Int? = null,
    )

    private data class OmittedRule(val stack: Any, val domain: ThermalDomain)
    private data class GameReleaseMatch(val domain: ThermalDomain, val scenario: String)

    private val gpuSpec = DomainSpec(
        domain = ThermalDomain.GPU,
        hookId = "sdhms-gpu-request",
        limitType = loader.loadClass("j5.e2"),
        applyLimit = loader.loadClass("j5.e2").getDeclaredMethod("k", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType),
        maximumHeld = loader.loadClass("j5.e2").checkedField("k", Boolean::class.javaPrimitiveType!!),
        requestedValue = valuesType.getMethod("l"),
        normalizeValue = { value -> value.takeIf { it > 0 } },
        expectedDvfsType = SdhmsGpuRequestLease.GPU_MAX,
    )

    // CPU / NPU リミッターはファーム差異に備えて安全に解決する（SM-S948Q API 37 で実機検証済み）
    private val cpuSpec: DomainSpec? = runCatching {
        val type = loader.loadClass("j5.c1")
        DomainSpec(
            domain = ThermalDomain.CPU,
            hookId = "sdhms-cpu-request",
            limitType = type,
            applyLimit = type.getDeclaredMethod("k", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType),
            maximumHeld = type.checkedField("k", Boolean::class.javaPrimitiveType!!),
            requestedValue = valuesType.getMethod("d"),
            normalizeValue = { value -> GpuHardwareReadings.toMhz(value.toLong()) },
        )
    }.onFailure { Log.w(TAG, "SDHMS CPU limiter reflection unavailable", it) }.getOrNull()

    private val npuSpec: DomainSpec? = runCatching {
        val type = loader.loadClass("j5.q2")
        DomainSpec(
            domain = ThermalDomain.NPU,
            hookId = "sdhms-npu-request",
            limitType = type,
            applyLimit = type.getDeclaredMethod("j", Int::class.javaPrimitiveType),
            maximumHeld = type.checkedField("i", Boolean::class.javaPrimitiveType!!),
            requestedValue = valuesType.getMethod("o"),
            normalizeValue = { value -> value.takeIf { it > 0 } },
        )
    }.onFailure { Log.w(TAG, "SDHMS NPU limiter reflection unavailable", it) }.getOrNull()

    private val specs: List<DomainSpec> = listOfNotNull(gpuSpec, cpuSpec, npuSpec)

    // 実行中シナリオから一時除外している標準ルール。設定オフ時に元の順序で復元するため LinkedHashMap を維持する。
    private val omitted = LinkedHashMap<Any, OmittedRule>()
    private val enabledDomains = EnumMap<ThermalDomain, Boolean>(ThermalDomain::class.java).apply {
        ThermalDomain.entries.forEach { put(it, false) }
    }
    private val main = Handler(Looper.getMainLooper())
    private val token = Binder()
    @Volatile private var context: Context? = null
    @Volatile private var gpuCeiling = GpuPerformanceSettings.SDHMS_UNKNOWN
    @Volatile private var cpuCeiling = GpuPerformanceSettings.SDHMS_UNKNOWN
    @Volatile private var npuState = GpuPerformanceSettings.SDHMS_UNKNOWN
    private var loggedConnection = false
    private val publishPending = AtomicBoolean()
    private val publish = Runnable {
        publishPending.set(false)
        publish()
    }
    private var observing = false
    private var receiving = false
    @Volatile private var retired = false
    private var requestLease: SdhmsGpuRequestLease? = null
    private val leaseTargets = EnumMap<ThermalDomain, SdhmsGpuRequestLease.Target>(ThermalDomain::class.java)
    private val sync = Runnable { sync() }
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = sync()
    }
    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = sync()
    }

    fun install() {
        check(add.returnType == Void.TYPE && remove.returnType == Void.TYPE)
        check(initialize.returnType == Void.TYPE && gpuSpec.applyLimit.returnType == Void.TYPE)
        check(gpuSpec.requestedValue.returnType == Int::class.javaPrimitiveType)
        check(getLimit.returnType == gpuSpec.limitType.superclass && manager.returnType == managerType)
        check(java.lang.reflect.Modifier.isStatic(manager.modifiers))
        check(limiterType.isAssignableFrom(temporaryType))
        check(scenarioName.returnType == String::class.java && scenarioActive.returnType == Boolean::class.javaPrimitiveType)
        module.hook(add).setId("sdhms-gpu-stack-add").intercept(::addRule)
        module.hook(remove).setId("sdhms-gpu-stack-remove").intercept(::removeRule)
        requestLease = runCatching {
            val lease = SdhmsGpuRequestLease(module, loader) {
                (handlerField.get(manager.invoke(null)) as? Handler) ?: main
            }
            val built = mutableListOf<SdhmsGpuRequestLease.Target>()
            for (spec in specs) {
                runCatching {
                    val target = SdhmsGpuRequestLease.Target(
                        domain = spec.domain,
                        applyLimit = spec.applyLimit,
                        dvfsField = lease.dvfsFieldOf(spec.limitType),
                        heldField = spec.maximumHeld,
                        requestedValue = spec.requestedValue,
                        expectedDvfsType = spec.expectedDvfsType,
                    )
                    leaseTargets[spec.domain] = target
                    built.add(target)
                }.onFailure { Log.w(TAG, "SDHMS ${spec.domain.name} lease unavailable", it) }
            }
            lease.install(built)
            lease
        }.onFailure { Log.w(TAG, "SDHMS request timeout lease unavailable", it) }.getOrNull()

        for (spec in specs) {
            check(spec.applyLimit.returnType == Void.TYPE && spec.requestedValue.returnType == Int::class.javaPrimitiveType)
            module.hook(spec.applyLimit).setId(spec.hookId).intercept { chain ->
                val limiter = chain.thisObject ?: return@intercept chain.proceed()
                val lease = requestLease
                val target = leaseTargets[spec.domain]
                val result = if (!retired && lease != null && target != null) {
                    lease.apply(target, limiter, chain)
                } else {
                    chain.proceed()
                }
                if (!retired) {
                    runCatching { sampleRequest(spec, limiter) }
                        .onFailure { Log.w(TAG, "Could not sample the SDHMS ${spec.domain.name} request", it) }
                }
                result
            }
        }
        module.hook(initialize).setId("sdhms-gpu-manager").intercept { chain ->
            val result = chain.proceed()
            (chain.args.firstOrNull() as? Context)?.let { app ->
                main.post { attach(app) }
            }
            result
        }
        Log.i(TAG, "SDHMS thermal hooks installed (${specs.joinToString { it.domain.name }})")
    }

    fun reconnect(previous: Context?, savedRules: Array<*>) {
        val owner = previous ?: runCatching { managerContext.get(manager.invoke(null)) as? Context }.getOrNull()
            ?: runCatching {
                Class.forName("android.app.ActivityThread").getDeclaredMethod("currentApplication")
                    .invoke(null) as? Application
            }.getOrNull()
        if (owner != null) main.post { attach(owner, savedRules) }
    }

    @Synchronized
    private fun attach(app: Context, savedRules: Array<*> = emptyArray<Any?>()) {
        if (retired || context != null || Process.myUserHandle() != UserHandle.getUserHandleForUid(0)) return
        val owner = app.applicationContext ?: app
        context = owner
        synchronized(omitted) {
            savedRules.filterIsInstance<Array<*>>().forEach { entry ->
                val rule = entry.getOrNull(0)
                val stack = entry.getOrNull(1)
                val match = rule?.let(::gameRelease)
                if (rule != null && stackType.isInstance(stack) && match != null) {
                    omitted[rule] = OmittedRule(requireNotNull(stack), match.domain)
                }
            }
        }
        observing = runCatching {
            val resolver = owner.contentResolver
            resolver.registerContentObserver(GpuPerformanceSettings.uri, false, observer)
            try {
                resolver.registerContentObserver(GpuPerformanceSettings.sdhmsRefreshUri, false, observer)
            } catch (error: RuntimeException) {
                resolver.unregisterContentObserver(observer)
                throw error
            }
        }.onFailure { Log.w(TAG, "Could not observe SDHMS thermal settings", it) }.isSuccess
        receiving = runCatching {
            owner.registerReceiver(unlocked, IntentFilter(Intent.ACTION_USER_UNLOCKED), Context.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        main.post(sync)
    }

    @Synchronized
    fun retire(): Array<Any?> {
        retired = true
        requestLease?.retire()
        main.removeCallbacks(sync)
        main.removeCallbacks(publish)
        context?.let {
            if (observing) it.contentResolver.unregisterContentObserver(observer)
            if (receiving) it.unregisterReceiver(unlocked)
        }
        return arrayOf(context, synchronized(omitted) {
            omitted.map { (rule, entry) -> arrayOf(rule, entry.stack) }.toTypedArray()
        })
    }

    private fun sync() {
        val owner = context ?: return
        if (retired) return
        runCatching {
            val settings = DisplaySettings.callRemote(owner.contentResolver, GpuPerformanceSettings.SDHMS_CONFIG)
                ?: return
            val requested = EnumMap<ThermalDomain, Boolean>(ThermalDomain::class.java).apply {
                put(ThermalDomain.GPU, settings.getBoolean(GpuPerformanceSettings.KEY_SDHMS))
                put(ThermalDomain.CPU, settings.getBoolean(GpuPerformanceSettings.KEY_SDHMS_CPU))
                put(ThermalDomain.NPU, settings.getBoolean(GpuPerformanceSettings.KEY_SDHMS_NPU))
            }
            val nativeManager = manager.invoke(null)
            val stack = stackField.get(nativeManager)
            val nativeHandler = handlerField.get(nativeManager) as? Handler
            if (stack != null && nativeHandler != null) {
                nativeHandler.post {
                    if (retired) return@post
                    runCatching { reconcile(stack, requested) }
                        .onFailure { Log.w(TAG, "Could not update the SDHMS thermal limiters", it) }
                    val limitRegistry = runCatching { limits.get(null) }.getOrNull()
                    if (limitRegistry != null) {
                        for (spec in specs) {
                            runCatching {
                                getLimit.invoke(limitRegistry, spec.domain.limiterName)?.let { limiter ->
                                    leaseTargets[spec.domain]?.let { target -> requestLease?.adopt(target, limiter) }
                                    sampleRequest(spec, limiter)
                                }
                            }.onFailure { Log.w(TAG, "Could not read the SDHMS ${spec.domain.name} request", it) }
                        }
                    }
                    schedulePublish()
                }
            } else {
                synchronized(enabledDomains) {
                    ThermalDomain.entries.forEach { domain ->
                        enabledDomains[domain] = requested[domain] == true
                    }
                }
                schedulePublish()
            }
        }.onFailure { Log.w(TAG, "Could not read SDHMS thermal settings", it) }
    }

    private fun sampleRequest(spec: DomainSpec, limiter: Any) = synchronized(limiter) {
        val next = if (spec.maximumHeld.getBoolean(limiter)) {
            spec.normalizeValue(spec.requestedValue.invoke(null) as Int) ?: GpuPerformanceSettings.SDHMS_UNKNOWN
        } else {
            GpuPerformanceSettings.SDHMS_NO_REQUEST
        }
        val changed = when (spec.domain) {
            ThermalDomain.GPU -> (gpuCeiling != next).also { if (it) gpuCeiling = next }
            ThermalDomain.CPU -> (cpuCeiling != next).also { if (it) cpuCeiling = next }
            ThermalDomain.NPU -> (npuState != next).also { if (it) npuState = next }
        }
        if (changed) schedulePublish()
    }

    private fun schedulePublish() {
        if (retired || context == null || !publishPending.compareAndSet(false, true)) return
        main.post(publish)
    }

    private fun publish() {
        val owner = context ?: return
        if (retired) return
        runCatching {
            val result = DisplaySettings.callRemote(owner.contentResolver, GpuPerformanceSettings.SDHMS_SESSION,
                Bundle().apply {
                    putBinder(GpuPerformanceSettings.KEY_SDHMS_TOKEN, token)
                    putInt(GpuPerformanceSettings.KEY_SDHMS_MAX_MHZ, gpuCeiling)
                    putInt(GpuPerformanceSettings.KEY_SDHMS_CPU_MAX_MHZ, cpuCeiling)
                    putInt(GpuPerformanceSettings.KEY_SDHMS_NPU_MAX_STATE, npuState)
                })
            if (result != null && !loggedConnection) {
                loggedConnection = true
                Log.i(TAG, "SDHMS thermal settings connected")
            }
        }.onFailure { Log.w(TAG, "Could not report the SDHMS thermal requests", it) }
    }

    private fun isDomainEnabled(domain: ThermalDomain): Boolean =
        synchronized(enabledDomains) { enabledDomains[domain] == true }

    private fun addRule(chain: Chain): Any? {
        val stack = chain.thisObject ?: return chain.proceed()
        val rule = chain.args[0] ?: return chain.proceed()
        if (retired) return chain.proceed()
        val match = gameRelease(rule) ?: return chain.proceed()
        if (!isDomainEnabled(match.domain)) return chain.proceed()
        return synchronized(monitor.get(stack)!!) {
            val rules = domainRules(stack, match.domain)
            if (isDomainEnabled(match.domain) && !retired && rules.any(baseType::isInstance) && rule !in rules) {
                remember(rule, stack, match)
                null
            } else {
                chain.proceed()
            }
        }
    }

    private fun removeRule(chain: Chain): Any? {
        val stack = chain.thisObject ?: return chain.proceed()
        val rule = chain.args[0] ?: return chain.proceed()
        if (retired || gameRelease(rule) == null) return chain.proceed()
        return synchronized(monitor.get(stack)!!) {
            val wasOmitted = synchronized(omitted) {
                omitted[rule]?.stack === stack && omitted.remove(rule) != null
            }
            if (wasOmitted) null else chain.proceed()
        }
    }

    private fun reconcile(stack: Any, requested: Map<ThermalDomain, Boolean>) = synchronized(monitor.get(stack)!!) {
        for (domain in ThermalDomain.entries) {
            val enable = requested[domain] == true
            synchronized(enabledDomains) { enabledDomains[domain] = enable }
            if (enable) {
                val rules = domainRules(stack, domain)
                // 標準のベースラインリミッターが存在しない場合は既存スタックをそのまま保つ
                if (!rules.any(baseType::isInstance)) continue
                for (rule in rules.toList()) {
                    val match = gameRelease(rule) ?: continue
                    if (match.domain != domain) continue
                    remove.invoke(stack, rule)
                    remember(rule, stack, match)
                }
            } else {
                val previous = synchronized(omitted) {
                    omitted.filterValues { it.stack === stack && it.domain == domain }.keys.toList()
                }
                for (rule in previous) {
                    val scenario = limiterScenario.get(rule)
                    if (scenarioActive.invoke(scenario) == true && rule !in domainRules(stack, domain)) {
                        add.invoke(stack, rule)
                    }
                    synchronized(omitted) { omitted.remove(rule) }
                }
            }
        }
    }

    private fun domainRules(stack: Any, domain: ThermalDomain): List<Any> =
        (stacks.get(stack) as? Map<*, *>)?.get(domain.limiterName).let { raw ->
            (raw as? List<*>)?.filterNotNull().orEmpty()
        }

    private fun remember(rule: Any, stack: Any, match: GameReleaseMatch) {
        if (synchronized(omitted) { omitted.put(rule, OmittedRule(stack, match.domain)) == null }) {
            Log.i(TAG, "SDHMS normal ${match.domain.name} temperature policy retained during ${match.scenario}")
        }
    }

    private fun gameRelease(rule: Any): GameReleaseMatch? {
        if (!temporaryType.isInstance(rule)) return null
        val scenario = limiterScenario.get(rule)
        if (!scenarioType.isInstance(scenario)) return null
        val name = scenarioName.invoke(scenario) as? String
        val limiter = limiterName.get(rule) as? String
        val isTemp = temporary.getBoolean(rule)
        val values = releaseValues.get(rule) as? IntArray
        for (domain in ThermalDomain.entries) {
            if (SdhmsGpuPolicy.isGameRelease(domain, name, limiter, isTemp, values)) {
                return GameReleaseMatch(domain, requireNotNull(name))
            }
        }
        return null
    }

    private fun Class<*>.checkedField(name: String, expected: Class<*>): Field =
        getDeclaredField(name).apply {
            check(type == expected)
            isAccessible = true
        }

    companion object {
        private const val TAG = "GalaxyGameMonitor"

        fun supportsDevice(): Boolean =
            Build.VERSION.SDK_INT == 37 && Build.MODEL == "SM-S948Q"
    }
}
