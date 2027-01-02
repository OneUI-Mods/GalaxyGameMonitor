package net.ryuya_dev.galaxygamemonitor

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.UnlockGate
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ゲームシナリオ中も SDHMS 標準の温度制御（GPU / CPU / NPU）をスタックに残すフック。
 * すべての対象クラス・メソッド・フィールドは機能別 DexKit リゾルバー（SdhmsDexResolvers）で動的解決する。
 */
internal class SdhmsGpuThermalHook(
    private val module: XposedModule,
    private val loader: ClassLoader,
    resolvedFeatures: Map<String, Map<String, String>?>,
) {
    private val stackBindings = requireNotNull(
        resolvedFeatures[SdhmsDexResolvers.FEATURE_STACK],
    ) { "SDHMS stack bindings could not be resolved via DexKit" }

    private val stackType = loader.loadClass(stackBindings.getValue("stackType"))
    private val limiterType = loader.loadClass(stackBindings.getValue("limiterType"))
    private val temporaryType = loader.loadClass(stackBindings.getValue("temporaryType"))
    private val scenarioBaseType = loader.loadClass(stackBindings.getValue("scenarioBaseType"))
    private val scenarioType = loader.loadClass(stackBindings.getValue("scenarioType"))
    private val baseType = loader.loadClass(stackBindings.getValue("baseType"))
    private val managerType = loader.loadClass(stackBindings.getValue("managerType"))
    private val limitsType = loader.loadClass(stackBindings.getValue("limitsType"))
    private val limiterBaseType = loader.loadClass(stackBindings.getValue("limiterBaseType"))

    private val limits = limitsType.checkedField(stackBindings.getValue("limitsSingletonField"), limitsType)
    private val getLimit = limitsType.getDeclaredMethod(stackBindings.getValue("getLimitMethod"), String::class.java).apply {
        isAccessible = true
    }
    private val add = stackType.getDeclaredMethod(stackBindings.getValue("addMethod"), limiterType).apply {
        isAccessible = true
    }
    private val remove = stackType.getDeclaredMethod(stackBindings.getValue("removeMethod"), limiterType).apply {
        isAccessible = true
    }
    private val monitor = stackType.checkedField(stackBindings.getValue("monitorField"), Any::class.java)
    private val stacks = stackType.checkedField(stackBindings.getValue("stacksField"), HashMap::class.java)
    private val limiterName = limiterType.checkedField(stackBindings.getValue("limiterNameField"), String::class.java)
    private val limiterScenario = limiterType.checkedField(stackBindings.getValue("limiterScenarioField"), scenarioBaseType)
    private val releaseValues = temporaryType.checkedField(stackBindings.getValue("releaseValuesField"), IntArray::class.java)
    private val temporary = temporaryType.checkedField(stackBindings.getValue("temporaryField"), Boolean::class.javaPrimitiveType!!)
    private val scenarioName = scenarioBaseType.getDeclaredMethod(stackBindings.getValue("scenarioNameMethod")).apply {
        isAccessible = true
    }
    private val scenarioActive = scenarioBaseType.getDeclaredMethod(stackBindings.getValue("scenarioActiveMethod")).apply {
        isAccessible = true
    }
    private val manager = managerType.getDeclaredMethod(stackBindings.getValue("managerSingletonMethod")).apply {
        isAccessible = true
    }
    private val initialize = managerType.getDeclaredMethod(
        stackBindings.getValue("managerInitMethod"),
        Context::class.java,
        Handler::class.java,
    ).apply { isAccessible = true }
    private val managerContext = managerType.checkedField(stackBindings.getValue("managerContextField"), Context::class.java)
    private val handlerField = managerType.checkedField(stackBindings.getValue("managerHandlerField"), Handler::class.java)
    private val stackField = managerType.checkedField(stackBindings.getValue("managerStackField"), stackType)

    /** 機能ごとの SDHMS リミッター解決結果（GPU / CPU / NPU）。 */
    private class DomainSpec(
        val domain: ThermalDomain,
        val hookId: String,
        val limitType: Class<*>,
        val applyLimit: Method,
        val dvfsFieldName: String,
        val maximumHeld: Field,
        val requestedValue: Method,
        val normalizeValue: (Int) -> Int?,
        val expectedDvfsType: Int? = null,
    )

    private data class GameReleaseMatch(val domain: ThermalDomain, val scenario: String)

    // 機能ごとに独立した DexKit 解析＋共有 LazyBridge 解決結果からリミッターを構築する
    private val gpuSpec: DomainSpec? = resolveDomainSpec(
        domain = ThermalDomain.GPU,
        hookId = "sdhms-gpu-request",
        bindings = resolvedFeatures[SdhmsDexResolvers.FEATURE_GPU],
        normalizeValue = { value -> GpuHardwareReadings.toMhz(value.toLong()) },
        expectedDvfsType = SdhmsGpuRequestLease.GPU_MAX,
    )

    private val cpuSpec: DomainSpec? = resolveDomainSpec(
        domain = ThermalDomain.CPU,
        hookId = "sdhms-cpu-request",
        bindings = resolvedFeatures[SdhmsDexResolvers.FEATURE_CPU],
        normalizeValue = { value -> GpuHardwareReadings.toMhz(value.toLong()) },
    )

    private val npuSpec: DomainSpec? = resolveDomainSpec(
        domain = ThermalDomain.NPU,
        hookId = "sdhms-npu-request",
        bindings = resolvedFeatures[SdhmsDexResolvers.FEATURE_NPU],
        normalizeValue = { value -> value.takeIf { it > 0 } },
    )

    private val specs: List<DomainSpec> = listOfNotNull(gpuSpec, cpuSpec, npuSpec)

    private val lifecycle = SdhmsRuleLifecycle(
        monitorOf = { stack -> requireNotNull(monitor.get(stack)) },
        active = { rule -> scenarioActive.invoke(limiterScenario.get(rule)) == true },
        contains = { stack, domain, rule -> rule in domainRules(stack, domain) },
        add = { stack, rule -> add.invoke(stack, rule) },
    )
    private val enabledDomains = EnumMap<ThermalDomain, Boolean>(ThermalDomain::class.java).apply {
        ThermalDomain.entries.forEach { put(it, false) }
    }
    private val main = Handler(Looper.getMainLooper())
    private val token = Binder()
    @Volatile private var context: Context? = null
    @Volatile private var gpuCeiling = GpuPerformanceSettings.SDHMS_UNKNOWN
    @Volatile private var cpuCeiling = GpuPerformanceSettings.SDHMS_UNKNOWN
    @Volatile private var npuState = GpuPerformanceSettings.SDHMS_UNKNOWN
    @Volatile private var loggedConnection = false
    private val publishPending = AtomicBoolean()
    private val publish = Runnable {
        publishPending.set(false)
        publish()
    }
    private var observing = false
    private var unlockHandle: CancelHandle = CancelHandle.NO_OP
    private val retired get() = lifecycle.retired
    private var requestLease: SdhmsGpuRequestLease? = null
    private val leaseTargets = EnumMap<ThermalDomain, SdhmsGpuRequestLease.Target>(ThermalDomain::class.java)
    private val sync = Runnable { sync() }
    private val retryBackoff = SdhmsRetryBackoff()
    private var needsConfig = true
    private val retry = Runnable {
        retryBackoff.onRetryStarted()
        if (needsConfig) sync() else publish()
    }
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    private fun resolveDomainSpec(
        domain: ThermalDomain,
        hookId: String,
        bindings: Map<String, String>?,
        normalizeValue: (Int) -> Int?,
        expectedDvfsType: Int? = null,
    ): DomainSpec? = runCatching {
        if (bindings == null) return null
        val limitClass = loader.loadClass(bindings.getValue("limitType"))
        val paramTypes = bindings.getValue("applyParams")
            .split(',')
            .filter { it.isNotEmpty() }
            .map { parseParamType(it) }
            .toTypedArray()
        val applyMethod = limitClass.getDeclaredMethod(bindings.getValue("applyMethod"), *paramTypes).apply {
            isAccessible = true
        }
        val heldField = limitClass.checkedField(bindings.getValue("heldField"), Boolean::class.javaPrimitiveType!!)
        val valuesClass = loader.loadClass(bindings.getValue("valuesType"))
        val getterMethod = valuesClass.getDeclaredMethod(bindings.getValue("valueGetterMethod")).apply {
            isAccessible = true
        }
        check(applyMethod.returnType == Void.TYPE && getterMethod.returnType == Int::class.javaPrimitiveType)
        DomainSpec(
            domain = domain,
            hookId = hookId,
            limitType = limitClass,
            applyLimit = applyMethod,
            dvfsFieldName = bindings.getValue("dvfsField"),
            maximumHeld = heldField,
            requestedValue = getterMethod,
            normalizeValue = normalizeValue,
            expectedDvfsType = expectedDvfsType,
        )
    }.onFailure { Log.w(TAG, "SDHMS ${domain.name} DexKit binding unavailable", it) }.getOrNull()

    private fun parseParamType(name: String): Class<*> = when (name) {
        "int" -> Int::class.javaPrimitiveType!!
        "boolean" -> Boolean::class.javaPrimitiveType!!
        "long" -> Long::class.javaPrimitiveType!!
        else -> loader.loadClass(name)
    }

    fun install(deoptSession: AutoDeoptSession? = null) {
        check(add.returnType == Void.TYPE && remove.returnType == Void.TYPE)
        check(initialize.returnType == Void.TYPE)
        check(getLimit.returnType == limiterBaseType && manager.returnType == managerType)
        check(java.lang.reflect.Modifier.isStatic(manager.modifiers))
        check(limiterType.isAssignableFrom(temporaryType))
        check(scenarioName.returnType == String::class.java && scenarioActive.returnType == Boolean::class.javaPrimitiveType)
        check(specs.isNotEmpty()) { "No SDHMS limiters resolved via DexKit" }

        val transaction = HookTransaction { Log.w(TAG, "Failed to roll back SDHMS hook", it) }
        try {
            transaction.addCleanup {
                // リースは個別に解放済みのため、ここでは参照だけを破棄する。
                requestLease = null
                leaseTargets.clear()
                retire()
            }
            transaction.addHook(module.hook(add).setId("sdhms-gpu-stack-add").intercept(::addRule))
            deoptSession?.record(add)
            transaction.addHook(module.hook(remove).setId("sdhms-gpu-stack-remove").intercept(::removeRule))
            deoptSession?.record(remove)

            // リースが利用できない環境でも、温度制御と要求値の計測は継続する。
            val leaseTx = HookTransaction { Log.w(TAG, "Failed to roll back SDHMS lease hook", it) }
            runCatching {
                val lease = SdhmsGpuRequestLease(module, loader, ::isLeaseActiveFor) {
                    (handlerField.get(manager.invoke(null)) as? Handler) ?: main
                }
                val builtTargets = specs.mapNotNull { spec ->
                    runCatching {
                        SdhmsGpuRequestLease.Target(
                            domain = spec.domain,
                            applyLimit = spec.applyLimit,
                            dvfsField = lease.dvfsFieldOf(spec.limitType, spec.dvfsFieldName),
                            heldField = spec.maximumHeld,
                            requestedValue = spec.requestedValue,
                            expectedDvfsType = spec.expectedDvfsType,
                        )
                    }.onFailure { Log.w(TAG, "SDHMS ${spec.domain.name} lease unavailable", it) }.getOrNull()
                }
                if (builtTargets.isNotEmpty()) {
                    lease.install(builtTargets, deoptSession, leaseTx)
                    val handles = leaseTx.commit()
                    transaction.addCleanup { lease.retire() }
                    handles.forEach { transaction.addHook(it) }
                    builtTargets.associateByTo(leaseTargets) { it.domain }
                    requestLease = lease
                }
            }.onFailure {
                leaseTx.rollback()
                Log.w(TAG, "SDHMS request timeout lease unavailable", it)
            }

            for (spec in specs) {
                val handle = module.hook(spec.applyLimit).setId(spec.hookId).intercept { chain ->
                    val limiter = chain.thisObject ?: return@intercept chain.proceed()
                    val lease = requestLease
                    val target = leaseTargets[spec.domain]
                    val result = if (!retired && lease != null && target != null && isLeaseActiveFor(spec.domain)) {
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
                transaction.addHook(handle)
                deoptSession?.record(spec.applyLimit)
            }
            transaction.addHook(module.hook(initialize).setId("sdhms-gpu-manager").intercept { chain ->
                val result = chain.proceed()
                if (!retired) {
                    (chain.args.firstOrNull() as? Context)?.let { app ->
                        main.post { if (!retired) attach(app) }
                    }
                }
                result
            })
            deoptSession?.record(initialize)
            deoptSession?.deoptimizeClassesSync(stackType, managerType, *specs.map { it.limitType }.toTypedArray())
            Log.i(TAG, "SDHMS DexKit thermal hooks installed (${specs.joinToString { it.domain.name }})")
            transaction.commit()
        } finally {
            transaction.rollback()
        }
    }

    /** 退避時に復元しなかった旧版のデータは、新しいフックの登録に先立って復元する。 */
    fun restoreLegacyRules(savedRules: Array<*>) {
        for (entry in savedRules) {
            if (entry !is Array<*>) continue
            val rule = entry.getOrNull(0) ?: continue
            val stack = entry.getOrNull(1) ?: continue
            if (!stackType.isInstance(stack)) continue
            runCatching {
                val match = gameRelease(rule) ?: return@runCatching
                lifecycle.change(stack) {
                    lifecycle.remember(rule, stack, match.domain)
                    lifecycle.restore(stack, match.domain)
                }
            }.onFailure { Log.w(TAG, "Could not restore previous SDHMS rule", it) }
        }
    }

    fun reconnect(previous: Context?, onAttached: (Context) -> Unit) {
        val owner = previous ?: runCatching { managerContext.get(manager.invoke(null)) as? Context }.getOrNull()
            ?: runCatching {
                Class.forName("android.app.ActivityThread").getDeclaredMethod("currentApplication")
                    .invoke(null) as? Application
            }.getOrNull()
        if (owner != null) main.post {
            if (retired) return@post
            attach(owner)
            if (!retired) context?.let(onAttached)
        }
    }

    @Synchronized
    fun attach(app: Context) {
        if (retired || context != null || Process.myUserHandle() != UserHandle.getUserHandleForUid(0)) return
        val owner = app.applicationContext ?: app
        context = owner
        ensureObserving(owner)
        if (!UnlockGate.isUnlocked(owner)) {
            unlockHandle = runCatching {
                UnlockGate.whenUnlocked(owner) { main.post { if (!retired) refresh() } }
            }.onFailure { Log.w(TAG, "Could not wait for user unlock", it) }.getOrDefault(CancelHandle.NO_OP)
        }
        main.post(sync)
    }

    @Synchronized
    private fun ensureObserving(owner: Context) {
        if (retired || observing) return
        observing = runCatching {
            GpuPerformanceSettings.registerSessionObserver(owner, GpuPerformanceSettings.sdhmsRefreshUri, observer)
        }.onFailure { Log.w(TAG, "Could not observe SDHMS thermal settings", it) }.isSuccess
    }

    @Synchronized
    fun retire(): Array<Any?> {
        // 新世代の解析や登録が失敗しても、標準ルールが残る状態で引き渡す。
        if (!lifecycle.retire { Log.w(TAG, "Could not restore SDHMS rule", it) }) {
            main.post(sync)
            error("SDHMS rule restoration incomplete")
        }
        main.removeCallbacks(retry)
        // 解除に失敗しても残りの処理を続け、次世代へ状態を引き継ぐ
        runCatching { requestLease?.retire() }
        runCatching { unlockHandle.cancel() }
        unlockHandle = CancelHandle.NO_OP
        main.removeCallbacks(sync)
        main.removeCallbacks(publish)
        context?.let { owner ->
            if (observing) {
                observing = false
                runCatching { owner.contentResolver.unregisterContentObserver(observer) }
            }
        }
        return arrayOf(context, emptyArray<Any?>())
    }

    @Synchronized
    private fun scheduleRetry() {
        if (retired) return
        val delay = retryBackoff.nextDelayMs() ?: return
        main.postDelayed(retry, delay)
    }

    private fun resetRetry() {
        main.removeCallbacks(retry)
        retryBackoff.reset()
    }

    private fun refresh() {
        resetRetry()
        main.removeCallbacks(sync)
        sync()
    }

    private fun sync() {
        val owner = context ?: return
        if (retired) return
        if (!observing) ensureObserving(owner)
        val settings = runCatching {
            DisplaySettings.callRemote(owner.contentResolver, GpuPerformanceSettings.SDHMS_CONFIG)
        }.onFailure { Log.w(TAG, "Could not read SDHMS thermal settings", it) }.getOrNull()
        needsConfig = settings == null
        if (settings == null) {
            scheduleRetry()
            return
        }
        runCatching {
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
                                    if (isLeaseActiveFor(spec.domain)) {
                                        leaseTargets[spec.domain]?.let { target -> requestLease?.adopt(target, limiter) }
                                    } else {
                                        requestLease?.release(limiter)
                                    }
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
        }.onFailure { Log.w(TAG, "Could not apply SDHMS thermal settings", it) }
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
        // 全機能が無効なときも値は保持し、初回接続後は設定画面からの同期時にまとめて報告する。
        if (changed && (!loggedConnection || hasAnyDomainEnabled())) schedulePublish()
    }

    private fun schedulePublish() {
        if (retired || context == null || !publishPending.compareAndSet(false, true)) return
        main.post(publish)
    }

    private fun publish() {
        val owner = context ?: return
        if (retired) return
        val result = runCatching {
            DisplaySettings.callRemote(owner.contentResolver, GpuPerformanceSettings.SDHMS_SESSION,
                Bundle().apply {
                    putBinder(GpuPerformanceSettings.KEY_SDHMS_TOKEN, token)
                    putInt(GpuPerformanceSettings.KEY_SDHMS_MAX_MHZ, gpuCeiling)
                    putInt(GpuPerformanceSettings.KEY_SDHMS_CPU_MAX_MHZ, cpuCeiling)
                    putInt(GpuPerformanceSettings.KEY_SDHMS_NPU_MAX_STATE, npuState)
                })
        }.onFailure { Log.w(TAG, "Could not report the SDHMS thermal requests", it) }.getOrNull()
        // 温度変化による単独の報告で、失敗中の設定取得の再試行を取り消さない。
        if (result == null) {
            scheduleRetry()
            return
        }
        if (!needsConfig) resetRetry()
        if (!loggedConnection) {
            loggedConnection = true
            Log.i(TAG, "SDHMS thermal settings connected")
        }
    }

    private fun isDomainEnabled(domain: ThermalDomain): Boolean =
        synchronized(enabledDomains) { enabledDomains[domain] == true }

    private fun hasAnyDomainEnabled(): Boolean = synchronized(enabledDomains) {
        enabledDomains.values.any { it }
    }

    private fun isLeaseActiveFor(domain: ThermalDomain): Boolean =
        isDomainEnabled(domain) || lifecycle.hasOmitted(domain)

    private fun addRule(chain: Chain): Any? {
        val stack = chain.thisObject ?: return chain.proceed()
        val rule = chain.args[0] ?: return chain.proceed()
        if (retired) return chain.proceed()
        val match = gameRelease(rule) ?: return chain.proceed()
        if (!isDomainEnabled(match.domain)) return chain.proceed()
        var skip = false
        lifecycle.change(stack) {
            val rules = domainRules(stack, match.domain)
            if (isDomainEnabled(match.domain) && rules.any(baseType::isInstance) && rule !in rules) {
                remember(rule, stack, match)
                skip = true
            }
        }
        return if (skip) null else chain.proceed()
    }

    private fun removeRule(chain: Chain): Any? {
        val stack = chain.thisObject ?: return chain.proceed()
        val rule = chain.args[0] ?: return chain.proceed()
        if (gameRelease(rule) == null) return chain.proceed()
        // 退避中にホストが削除したルールも復元候補から外す。
        return synchronized(monitor.get(stack)!!) {
            if (lifecycle.forget(rule, stack)) null else chain.proceed()
        }
    }

    private fun reconcile(stack: Any, requested: Map<ThermalDomain, Boolean>) = lifecycle.change(stack) {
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
                lifecycle.restore(stack, domain)
            }
        }
    }

    private fun domainRules(stack: Any, domain: ThermalDomain): List<Any> =
        (stacks.get(stack) as? Map<*, *>)?.get(domain.limiterName).let { raw ->
            (raw as? List<*>)?.filterNotNull().orEmpty()
        }

    private fun remember(rule: Any, stack: Any, match: GameReleaseMatch) {
        if (lifecycle.remember(rule, stack, match.domain)) {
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

        /** SDHMS 側の 4 機能を 1 回の共有 LazyBridge で一括解決するためのスキャナ定義。 */
        val featureScanners: Map<String, (org.luckypray.dexkit.DexKitBridge) -> Map<String, String>?> = linkedMapOf(
            SdhmsDexResolvers.FEATURE_STACK to SdhmsDexResolvers::resolveStack,
            SdhmsDexResolvers.FEATURE_GPU to SdhmsDexResolvers::resolveGpuLimiter,
            SdhmsDexResolvers.FEATURE_CPU to SdhmsDexResolvers::resolveCpuLimiter,
            SdhmsDexResolvers.FEATURE_NPU to SdhmsDexResolvers::resolveNpuLimiter,
        )

        fun supportsDevice(): Boolean = GpuPerformanceSettings.supportedOnPlatform
    }
}
