package net.ryuya_dev.galaxygamemonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.StrictMode
import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.HookTransaction
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Modifier

/** 正常時のゲーム判定と Provider 障害時の再試行を分ける。 */
internal class GosSyncSchedule {
    private val failures = SdhmsRetryBackoff()

    fun start(refresh: Boolean) {
        if (refresh) failures.reset() else failures.onRetryStarted()
    }

    fun nextDelayMs(game: Boolean, failed: Boolean): Long? {
        if (failed) return failures.nextDelayMs()
        failures.reset()
        return if (game) 2_000L else null
    }
}

/** GOS の周波数要求を Samsung の共通サービスに届く前に処理する。 */
internal class GosPerformanceHook(private val module: XposedModule) {
    private val main = Handler(Looper.getMainLooper())
    private val requests = mutableMapOf<Int, FrequencyRequest>()
    private val sending = ThreadLocal<Boolean>()
    private val stateLock = Any()
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = sync(refreshConfig = true)
    }
    private val schedule = GosSyncSchedule()
    private val retry = Runnable { sync() }
    private val connection = Binder()
    private val screenState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (shouldSyncOnScreenChange()) sync(refreshConfig = true)
        }
    }
    private var context: Context? = null
    private var gameState: SamsungGameState? = null
    @Volatile private var retired = false
    private var game = false
    private var matchedGpu = false
    private var matchedCpu = false
    private var matchedNpu = false
    // 消灯で適用を解除しても、点灯時の判定には最後に取得できた設定を使う。
    private var initialSyncDone = false
    private var bypass = BypassConfig()
    private var appliedBypass = bypass
    @Volatile private var frequencyService: IBinder? = null
    private var acquireCode = 0
    private var releaseCode = 0
    @Volatile private var observingConfig = false

    // Provider との接続と最後に受理された報告はメインハンドラーで管理する。
    private var provider: ProviderConnection? = null
    private var lastReported: Session? = null

    fun install(
        loader: ClassLoader,
        ipmBindings: Map<String, String>? = null,
        deoptSession: AutoDeoptSession? = null,
    ) {
        val ipmClassName = ipmBindings?.get("ipmClass") ?: "${GpuPerformanceSettings.GOS}.ipm.Ipm"
        val startMethodName = ipmBindings?.get("startMethod") ?: "start"
        val stopMethodName = ipmBindings?.get("stopMethod") ?: "stop"
        val shouldRunFieldName = ipmBindings?.get("shouldRunField") ?: "mShouldRun"

        val ipm = loader.loadClass(ipmClassName)
        // 送信するデータと同じ型・順序のメソッドがある場合だけフックする。
        val stub = Class.forName("$DESCRIPTOR\$Stub")
        val manager = stub.interfaces.single { it.name == DESCRIPTOR }
        val intType = Int::class.javaPrimitiveType!!
        check(manager.getDeclaredMethod(
            "acquire", intType, intType, String::class.java, intType, IntArray::class.java,
        ).returnType == Void.TYPE)
        check(manager.getDeclaredMethod("release", intType, intType).returnType == Void.TYPE)
        acquireCode = stub.getDeclaredField("TRANSACTION_acquire").apply { isAccessible = true }.getInt(null)
        releaseCode = stub.getDeclaredField("TRANSACTION_release").apply { isAccessible = true }.getInt(null)
        val transact = Class.forName("android.os.BinderProxy").getDeclaredMethod(
            "transact", Int::class.javaPrimitiveType, Parcel::class.java, Parcel::class.java, Int::class.javaPrimitiveType,
        )
        val start = ipm.getDeclaredMethod(startMethodName, String::class.java, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        val stop = ipm.getDeclaredMethod(stopMethodName)
        val started = ipm.getDeclaredField(shouldRunFieldName).apply { isAccessible = true }
        // 旧版のクラス名で解決した場合も、フック内で読み出すフィールドと呼び出し元を検証する。
        check(started.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(started.modifiers))
        check(!Modifier.isStatic(start.modifiers) && !Modifier.isStatic(stop.modifiers))
        check(start.returnType == Void.TYPE && stop.returnType == Void.TYPE)
        check(acquireCode > 0 && releaseCode > 0 && acquireCode != releaseCode)
        val transaction = HookTransaction { Log.w(TAG, "Failed to roll back GOS hook", it) }
        try {
            transaction.addCleanup { retire() }
            transaction.addHook(module.hook(transact).setId("gos-gpu-frequency-request").intercept(::transact))
            deoptSession?.record(transact)
            transaction.addHook(module.hook(start).setId("gos-performance-game-start").intercept { chain ->
                if (!retired) setGame(true)
                try {
                    chain.proceed()
                } finally {
                    if (!retired) setGame(started.getBoolean(chain.thisObject))
                }
            })
            deoptSession?.record(start)
            transaction.addHook(module.hook(stop).setId("gos-performance-game-stop").intercept { chain ->
                try {
                    chain.proceed()
                } finally {
                    if (!retired) setGame(false)
                }
            })
            deoptSession?.record(stop)
            deoptSession?.deoptimizeClassesSync(ipm)
            Log.i(TAG, "GOS performance hooks installed (DexKit=${ipmBindings != null})")
            transaction.commit()
        } finally {
            transaction.rollback()
        }
    }

    fun attach(context: Context, saved: Bundle? = null) {
        val userManager = context.getSystemService(android.os.UserManager::class.java)
        if (userManager?.isSystemUser != true) return
        synchronized(stateLock) {
            if (retired || this.context != null) return
            this.context = context.applicationContext ?: context
            gameState = SamsungGameState(this.context ?: context)
            game = saved?.getBoolean(GpuPerformanceSettings.KEY_GAME) == true
            saved?.getParcelableArrayList("requests", Bundle::class.java)?.forEach { entry ->
                val binder = entry.getBinder("binder") ?: return@forEach
                val tag = entry.getString("tag") ?: return@forEach
                val resources = entry.getIntArray("resources") ?: return@forEach
                val token = entry.getInt("token")
                trackRequest(requests, token, FrequencyRequest(binder, token, tag, entry.getInt("hint"), resources))
            }
        }
        frequencyService = runCatching {
            Class.forName("android.os.ServiceManager").getDeclaredMethod("getService", String::class.java)
                .invoke(null, "CustomFrequencyManagerService") as? IBinder
        }.onFailure { Log.w(TAG, "Could not resolve Samsung's frequency service", it) }.getOrNull()
        synchronized(stateLock) {
            if (retired) return
            ensureObserving(context)
            runCatching {
                val actions = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
                context.registerReceiver(screenState, actions, Context.RECEIVER_NOT_EXPORTED)
            }.onFailure { Log.w(TAG, "Could not observe screen power changes", it) }
            main.post(retry)
        }
    }

    private fun ensureObserving(owner: Context): Unit = synchronized(stateLock) {
        if (retired || observingConfig) return
        observingConfig = runCatching {
            GpuPerformanceSettings.registerSessionObserver(owner, GpuPerformanceSettings.gosRefreshUri, observer)
        }.onFailure { Log.w(TAG, "Could not observe GPU performance settings", it) }.isSuccess
    }

    fun retire(): Array<Any?> {
        val saved = synchronized(stateLock) {
            retired = true
            // 次世代フック導入前に元の GOS 要求値へ戻す
            setBypass(BypassConfig())
            val state = Bundle().apply {
                putBoolean(GpuPerformanceSettings.KEY_GAME, game)
                putParcelableArrayList("requests", ArrayList(requests.values.map { request ->
                    Bundle().apply {
                        putBinder("binder", request.binder)
                        putInt("token", request.token)
                        putString("tag", request.tag)
                        putInt("hint", request.hint)
                        putIntArray("resources", request.resources)
                    }
                }))
            }
            requests.clear()
            arrayOf(context, state)
        }
        main.removeCallbacksAndMessages(null)
        main.post(::disconnectProvider)
        (saved[0] as? Context)?.let { owner ->
            runCatching { owner.contentResolver.unregisterContentObserver(observer) }
            runCatching { owner.unregisterReceiver(screenState) }
        }
        return saved
    }

    private fun setGame(active: Boolean) {
        synchronized(stateLock) {
            if (retired || game == active) return
            game = active
            if (!active) {
                requests.clear()
                matchedGpu = false
                matchedCpu = false
                matchedNpu = false
            }
        }
        main.post { sync(refreshConfig = true) }
    }

    private fun shouldSyncOnScreenChange(): Boolean = synchronized(stateLock) {
        shouldSyncOnScreenChange(game, bypass, initialSyncDone, observingConfig)
    }

    private fun sync(refreshConfig: Boolean = false) {
        main.removeCallbacks(retry)
        schedule.start(refreshConfig)
        val owner = synchronized(stateLock) { if (retired) null else context } ?: return
        val wasObserving = observingConfig
        if (!wasObserving) ensureObserving(owner)
        val foreground = gameState?.isActive() == true
        val reported = synchronized(stateLock) {
            if (retired) return
            if (game && !foreground) requests.clear()
            game = foreground
            session()
        }
        if (!refreshConfig && wasObserving && provider?.token?.isBinderAlive == true && reported == lastReported) {
            schedulePoll()
            return
        }
        val reply = report(owner, reported)
        rememberPublication(reply, reported)
        val configured = readBypassConfig(owner, reply)
        val corrected = synchronized(stateLock) {
            if (retired) return
            if (configured != null) {
                bypass = configured
                initialSyncDone = true
            }
            val target = if (game && configured != null) configured else BypassConfig()
            if (appliedBypass == target) null else {
                setBypass(target)
                session().takeIf { it != reported }
            }
        }
        var failed = configured == null
        if (configured != null && corrected != null) {
            val correction = report(owner, corrected)
            rememberPublication(correction, corrected)
            failed = correction == null
        }
        if (failed) lastReported = null
        schedulePoll(retryOnFailure = failed)
    }

    private fun readBypassConfig(owner: Context, reply: Bundle?): BypassConfig? {
        if (reply?.containsKey(GpuPerformanceSettings.KEY_BYPASS) == true) {
            return BypassConfig(
                gpu = reply.getBoolean(GpuPerformanceSettings.KEY_BYPASS),
                cpu = reply.getBoolean(GpuPerformanceSettings.KEY_BYPASS_CPU),
                npu = reply.getBoolean(GpuPerformanceSettings.KEY_BYPASS_NPU),
            )
        }
        if (reply == null) return null
        return runCatching {
            val remote = GpuPerformanceSettings.readRemote(owner)
            BypassConfig(
                gpu = remote.getBoolean(GpuPerformanceSettings.KEY_BYPASS),
                cpu = remote.getBoolean(GpuPerformanceSettings.KEY_BYPASS_CPU),
                npu = remote.getBoolean(GpuPerformanceSettings.KEY_BYPASS_NPU),
            )
        }.getOrNull()
    }

    private fun schedulePoll(retryOnFailure: Boolean = false) {
        val active = synchronized(stateLock) { if (retired) return else game }
        val delay = schedule.nextDelayMs(active, retryOnFailure) ?: return
        main.postDelayed(retry, delay)
    }

    private fun rememberPublication(reply: Bundle?, session: Session) {
        val token = reply?.getBinder(GpuPerformanceSettings.KEY_PROVIDER_TOKEN)
        if (token == null) {
            disconnectProvider()
            return
        }
        if (provider?.token != token) {
            disconnectProvider()
            val death = IBinder.DeathRecipient {
                main.post {
                    if (provider?.token != token) return@post
                    disconnectProvider()
                    if (synchronized(stateLock) { !retired && game }) sync()
                }
            }
            if (runCatching { token.linkToDeath(death, 0) }.isFailure) return
            provider = ProviderConnection(token, death)
        }
        lastReported = session
    }

    private fun disconnectProvider() {
        provider?.let { connection ->
            runCatching { connection.token.unlinkToDeath(connection.death, 0) }
        }
        provider = null
        lastReported = null
    }

    private data class ProviderConnection(val token: IBinder, val death: IBinder.DeathRecipient)

    internal data class BypassConfig(
        val gpu: Boolean = false,
        val cpu: Boolean = false,
        val npu: Boolean = false,
    ) {
        val anyEnabled: Boolean get() = gpu || cpu || npu
    }

    private fun session() = Session(
        game = game,
        matchedGpu = matchedGpu && appliedBypass.gpu,
        gpuCeiling = if (game) requests.values.minOfOrNull { it.gpuCeiling ?: Int.MAX_VALUE }
            ?.takeUnless { it == Int.MAX_VALUE } else null,
        matchedCpu = matchedCpu && appliedBypass.cpu,
        cpuCeiling = if (game) requests.values.minOfOrNull { it.cpuCeiling ?: Int.MAX_VALUE }
            ?.takeUnless { it == Int.MAX_VALUE } else null,
        matchedNpu = matchedNpu && appliedBypass.npu,
        npuState = if (game) requests.values.maxOfOrNull { it.npuState ?: 0 }
            ?.takeUnless { it <= 0 } else null,
    )

    private fun report(owner: Context, session: Session): Bundle? = runCatching {
        DisplaySettings.callRemote(owner.contentResolver, GpuPerformanceSettings.GOS_SESSION,
            Bundle().apply {
                putBinder(GpuPerformanceSettings.KEY_GOS_TOKEN, connection)
                putBoolean(GpuPerformanceSettings.KEY_GAME, session.game)
                putBoolean(GpuPerformanceSettings.KEY_MATCHED, session.matchedGpu)
                putBoolean(GpuPerformanceSettings.KEY_MATCHED_CPU, session.matchedCpu)
                putBoolean(GpuPerformanceSettings.KEY_MATCHED_NPU, session.matchedNpu)
                session.gpuCeiling?.let { putInt(GpuPerformanceSettings.KEY_GOS_MAX_MHZ, it) }
                session.cpuCeiling?.let { putInt(GpuPerformanceSettings.KEY_GOS_CPU_MAX_MHZ, it) }
                session.npuState?.let { putInt(GpuPerformanceSettings.KEY_GOS_NPU_MAX_STATE, it) }
            })
    }.getOrNull()

    private data class Session(
        val game: Boolean,
        val matchedGpu: Boolean,
        val gpuCeiling: Int?,
        val matchedCpu: Boolean,
        val cpuCeiling: Int?,
        val matchedNpu: Boolean,
        val npuState: Int?,
    )

    private fun setBypass(config: BypassConfig) {
        if (appliedBypass == config) return
        appliedBypass = config
        if (!config.gpu) matchedGpu = false
        if (!config.cpu) matchedCpu = false
        if (!config.npu) matchedNpu = false
        for (request in requests.values) {
            runCatching { send(request, config) }.onSuccess { success ->
                if (success) markBypassed(request, config)
            }.onFailure { Log.w(TAG, "Could not update a GOS frequency request", it) }
        }
    }

    private fun transact(chain: Chain): Any? {
        if (retired) return chain.proceed()
        val binder = frequencyService ?: return chain.proceed()
        if (chain.thisObject !== binder) return chain.proceed()
        if (sending.get() == true) return chain.proceed()
        val code = chain.args[0] as Int
        if (code != acquireCode && code != releaseCode) return chain.proceed()
        if (chain.args[2] != null || chain.args[3] != IBinder.FLAG_ONEWAY) return chain.proceed()
        val data = chain.args[1] as? Parcel ?: return chain.proceed()
        val request = decode(binder, data, acquire = code == acquireCode) ?: return chain.proceed()
        val handled = synchronized(stateLock) {
            if (retired) return@synchronized false
            if (request.resources == null || !request.hasTrackedCeiling) {
                requests.remove(request.token)
                return@synchronized false
            }
            val first = requests.isEmpty()
            // 後から元の要求を復元できないトークンは加工せずホストに渡す。
            if (!trackRequest(requests, request.token, request)) return@synchronized false
            if (first) main.post(retry)
            if (!game || !request.matchesAny(appliedBypass)) return@synchronized false
            if (!runCatching { send(request, appliedBypass) }.getOrDefault(false)) return@synchronized false
            if (markBypassed(request, appliedBypass)) main.post(retry)
            true
        }
        return if (handled) true else chain.proceed()
    }

    private fun markBypassed(request: FrequencyRequest, config: BypassConfig): Boolean {
        var changed = false
        if (config.gpu && request.gpuCeiling != null && !matchedGpu) {
            matchedGpu = true
            Log.i(TAG, "Filtered a GOS GPUMaxFreq request")
            changed = true
        }
        if (config.cpu && request.cpuCeiling != null && !matchedCpu) {
            matchedCpu = true
            Log.i(TAG, "Filtered a GOS CPUMaxFreq request")
            changed = true
        }
        if (config.npu && request.npuState != null && !matchedNpu) {
            matchedNpu = true
            Log.i(TAG, "Filtered a GOS NPUMaxFreq request")
            changed = true
        }
        return changed
    }

    private fun decode(binder: IBinder, data: Parcel, acquire: Boolean): FrequencyRequest? {
        if (data.dataSize() !in 64..2048) return null
        val position = data.dataPosition()
        val policy = StrictMode.getThreadPolicy()
        return try {
            data.setDataPosition(0)
            data.enforceInterface(DESCRIPTOR)
            if (data.readInt() != Process.myPid()) return null
            val token = data.readInt()
            if (!acquire) {
                return FrequencyRequest(binder, token, null, 0, null).takeIf { data.dataAvail() == 0 }
            }
            val tag = data.readString() ?: return null
            if (!isGosTag(tag)) return null
            val hint = data.readInt()
            val resources = data.createIntArray() ?: return null
            if (data.dataAvail() != 0 || resources.size % 2 != 0) return null
            FrequencyRequest(binder, token, tag, hint, resources)
        } catch (_: RuntimeException) {
            null
        } finally {
            data.setDataPosition(position)
            StrictMode.setThreadPolicy(policy)
        }
    }

    private fun send(request: FrequencyRequest, config: BypassConfig): Boolean {
        val packet = Parcel.obtain(request.binder)
        sending.set(true)
        return try {
            packet.writeInterfaceToken(DESCRIPTOR)
            packet.writeInt(Process.myPid())
            packet.writeInt(request.token)
            val resources = requireNotNull(request.resources)
            val output = filterResources(resources, config.gpu, config.cpu, config.npu)
            if (output.isEmpty() && request.hint == NO_HINT) {
                request.binder.transact(releaseCode, packet, null, IBinder.FLAG_ONEWAY)
            } else {
                packet.writeString(request.tag)
                packet.writeInt(request.hint)
                packet.writeIntArray(output)
                request.binder.transact(acquireCode, packet, null, IBinder.FLAG_ONEWAY)
            }
        } finally {
            sending.remove()
            packet.recycle()
        }
    }

    private data class FrequencyRequest(val binder: IBinder, val token: Int, val tag: String?, val hint: Int, val resources: IntArray?) {
        val gpuCeiling = resources?.let(::requestedGpuCeiling)
        val cpuCeiling = resources?.let(::requestedCpuCeiling)
        val npuState = resources?.let(::requestedNpuState)
        val hasTrackedCeiling get() = gpuCeiling != null || cpuCeiling != null || npuState != null

        fun matchesAny(config: BypassConfig): Boolean =
            (config.gpu && gpuCeiling != null) ||
                (config.cpu && cpuCeiling != null) ||
                (config.npu && npuState != null)
    }

    companion object {
        private const val TAG = "GalaxyGameMonitor"

        /** GOS 側の機能を DexKit 解決するためのスキャナ定義。 */
        val featureScanners: Map<String, (org.luckypray.dexkit.DexKitBridge) -> Map<String, String>?> = linkedMapOf(
            GosDexResolver.FEATURE_IPM to GosDexResolver::resolveIpm,
        )
        private const val DESCRIPTOR = "android.os.ICustomFrequencyManager"
        private const val GPU_MAX = 536875010 // GPU の周波数上限 0x20001002 (GPUMaxFreq)
        private const val CPU_MAX = 301993986 // CPU 全体の周波数上限 0x12001002 (CPUMaxFreq)
        private const val CPU_LITTLE_MAX = 285216770 // 省電力コアの周波数上限 0x11001002 (CPULittleMaxFreq)
        private const val CPU_BIG_MAX = 285216772 // 高性能コアの周波数上限 0x11001004 (CPUBigMaxFreq)
        private const val CPU_PRIME_MAX = 285216774 // 最上位コアの周波数上限 0x11001006 (CPUPrimeMaxFreq)
        private const val NPU_MAX = 1342181378 // NPU の上限 0x50001002 (NPUMaxFreq)
        private const val NO_HINT = -999
        private const val REQUEST_LIMIT = 32

        internal fun shouldSyncOnScreenChange(
            game: Boolean,
            bypass: BypassConfig,
            initialSyncDone: Boolean,
            observingConfig: Boolean,
        ): Boolean = game || bypass.anyEnabled || !initialSyncDone || !observingConfig

        internal fun <T> trackRequest(requests: MutableMap<Int, T>, token: Int, request: T): Boolean {
            if (requests.size >= REQUEST_LIMIT && token !in requests) return false
            requests[token] = request
            return true
        }

        private fun isCpuMaxResource(id: Int): Boolean =
            id == CPU_MAX || id == CPU_LITTLE_MAX || id == CPU_BIG_MAX || id == CPU_PRIME_MAX

        private fun isGosTag(tag: String): Boolean {
            val normalized = tag.replace('/', '.')
            return normalized == GpuPerformanceSettings.GOS || normalized.startsWith("${GpuPerformanceSettings.GOS}.")
        }

        private fun requestedGpuCeiling(resources: IntArray): Int? {
            var minimum = Int.MAX_VALUE
            for (index in resources.indices step 2) {
                if (resources[index] != GPU_MAX) continue
                val mhz = GpuHardwareReadings.toMhz(resources[index + 1].toLong()) ?: continue
                minimum = minOf(minimum, mhz)
            }
            return minimum.takeUnless { it == Int.MAX_VALUE }
        }

        private fun requestedCpuCeiling(resources: IntArray): Int? {
            var minimum = Int.MAX_VALUE
            for (index in resources.indices step 2) {
                if (!isCpuMaxResource(resources[index])) continue
                val mhz = GpuHardwareReadings.toMhz(resources[index + 1].toLong()) ?: continue
                minimum = minOf(minimum, mhz)
            }
            return minimum.takeUnless { it == Int.MAX_VALUE }
        }

        private fun requestedNpuState(resources: IntArray): Int? {
            var strongest = 0
            for (index in resources.indices step 2) {
                if (resources[index] != NPU_MAX) continue
                val state = resources[index + 1]
                if (state > strongest) strongest = state
            }
            return strongest.takeIf { it > 0 }
        }

        /** 指定ドメイン（GPU / CPU / NPU）の上限リソースペアを配列から除外する。 */
        internal fun filterResources(
            resources: IntArray,
            suppressGpu: Boolean,
            suppressCpu: Boolean,
            suppressNpu: Boolean,
        ): IntArray {
            if (!suppressGpu && !suppressCpu && !suppressNpu) return resources
            var kept = 0
            for (index in resources.indices step 2) {
                val id = resources[index]
                val drop = (suppressGpu && id == GPU_MAX) ||
                    (suppressCpu && isCpuMaxResource(id)) ||
                    (suppressNpu && id == NPU_MAX)
                if (!drop) kept += 2
            }
            if (kept == resources.size) return resources
            val output = IntArray(kept)
            var out = 0
            for (index in resources.indices step 2) {
                val id = resources[index]
                val drop = (suppressGpu && id == GPU_MAX) ||
                    (suppressCpu && isCpuMaxResource(id)) ||
                    (suppressNpu && id == NPU_MAX)
                if (drop) continue
                output[out++] = id
                output[out++] = resources[index + 1]
            }
            return output
        }

        internal fun withoutGpuMax(resources: IntArray): IntArray =
            filterResources(resources, suppressGpu = true, suppressCpu = false, suppressNpu = false)
    }
}
