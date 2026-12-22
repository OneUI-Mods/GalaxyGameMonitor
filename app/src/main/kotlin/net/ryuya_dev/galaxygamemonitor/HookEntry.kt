package net.ryuya_dev.galaxygamemonitor

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import android.os.UserManager
import android.util.Log
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import dev.ryuya.xposedkit.AutoDeoptSession
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import org.json.JSONArray
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class HookEntry : XposedModule() {
    private var processName: String? = null
    private val attached = mutableMapOf<Method, GameBoosterDisplaySettings>()
    @Volatile private var hostLoader: ClassLoader? = null
    @Volatile private var hostApkPath: String? = null
    private var hostContext: Context? = null
    private var connectedProxy: Class<*>? = null
    @Volatile private var monitorOverlay: MonitorOverlay? = null
    private var monitorSettingsEntry: GameBoosterMonitorSettings? = null
    private var gameMemory: GameMemory? = null
    private val monitorCapture = MonitorCapture()
    private val inGameSettings = InGameMonitorSettings()
    private val boosterGameSession = BoosterGameSession()
    private var gosPerformance: GosPerformanceHook? = null
    private var sdhmsGpuThermal: SdhmsGpuThermalHook? = null
    @Volatile private var crashGuard: CrashGuard? = null
    @Volatile private var deoptSession: AutoDeoptSession? = null
    @Volatile private var proxyDeoptSession: AutoDeoptSession? = null
    @Volatile private var retired = false
    private val loggedCpu = AtomicBoolean()
    private val loggedGpuMode = AtomicReference<Boolean?>()

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
        runCatching { DexFeatureCache.configureModule(moduleApplicationInfo) }
    }

    private fun newDeoptSession(loader: ClassLoader, feature: String) = AutoDeoptSession(
        module = this,
        loader = loader,
        moduleInfo = runCatching { moduleApplicationInfo }.getOrNull(),
        moduleVersion = BuildConfig.VERSION_CODE,
        feature = feature,
        logTag = TAG,
    )

    @Synchronized
    private fun startDeoptSession(loader: ClassLoader, feature: String): AutoDeoptSession {
        deoptSession?.retire()
        return newDeoptSession(loader, feature).also { session ->
            // 非同期の解決中にホットリロードが始まった場合は旧世代の解析を再開しない。
            if (retired) session.retire() else deoptSession = session
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage || param.packageName != processName) return
        hostLoader = param.classLoader
        if (param.packageName == GpuPerformanceSettings.GOS) {
            if (GpuPerformanceSettings.supportedOnPlatform) {
                // Application.attach 時に CrashGuard を評価し、キャッシュミス時はバックグラウンドで DexKit 解析する
                hookAppAttachOnce("gos-dexkit-bootstrap") { app ->
                    if (!checkCrashGuard(app)) return@hookAppAttachOnce
                    val apkPath = app.applicationInfo.sourceDir
                    hostContext = app
                    hostApkPath = apkPath
                    resolveFeaturesOrAsync(app, apkPath, GosPerformanceHook.featureScanners) { resolved ->
                        if (retired) return@resolveFeaturesOrAsync
                        val performance = installGosHook(param.classLoader, apkPath, resolved)
                            ?: return@resolveFeaturesOrAsync
                        performance.attach(app)
                        deoptSession?.scheduleCallGraph(app)
                    }
                }
            }
            return
        }
        if (param.packageName == GpuPerformanceSettings.SDHMS) {
            if (!SdhmsGpuThermalHook.supportsDevice()) return
            hookAppAttachOnce("sdhms-dexkit-bootstrap") { app ->
                if (!checkCrashGuard(app)) return@hookAppAttachOnce
                val apkPath = app.applicationInfo.sourceDir
                hostContext = app
                hostApkPath = apkPath
                resolveFeaturesOrAsync(app, apkPath, SdhmsGpuThermalHook.featureScanners) { resolved ->
                    if (retired) return@resolveFeaturesOrAsync
                    val thermal = installSdhmsHook(param.classLoader, apkPath, resolved)
                        ?: return@resolveFeaturesOrAsync
                    thermal.attach(app)
                    deoptSession?.scheduleCallGraph(app)
                }
            }
            return
        }
        if (param.packageName != DisplaySettings.GAME_BOOSTER) return

        hookAppAttachOnce("gb-dexkit-bootstrap") { app ->
            if (!checkCrashGuard(app)) return@hookAppAttachOnce
            val apkPath = app.applicationInfo.sourceDir
            hostContext = app
            hostApkPath = apkPath
            startDeoptSession(param.classLoader, "game_booster")
            installWindowHook()
            resolveFeaturesOrAsync(app, apkPath, gameBoosterScanners) { resolved ->
                if (retired) return@resolveFeaturesOrAsync
                installConnectionHook(param.classLoader, resolved[GameBoosterDexResolvers.FEATURE_TELEMETRY])
                installSettingsHook(param.classLoader, resolved[GameBoosterDexResolvers.FEATURE_SETTINGS])
                deoptSession?.scheduleCallGraph(app)
            }
        }
    }

    /**
     * ホスト起動時に CrashGuard を評価・arm する。
     * ブロック中は対象ホストの全フック登録を抑止し、許可時は 20 秒後の healthy() タイマーを登録する。
     */
    private fun checkCrashGuard(app: Application): Boolean {
        val hostName = processName ?: app.packageName
        return runCatching {
            val guard = CrashGuard.forHost(app, hostName).also { crashGuard = it }
            val generation = CrashGuard.currentGeneration(app)
            val exits = CrashGuard.collectExitRecords(app)
            val now = System.currentTimeMillis()
            val pid = Process.myPid()

            var result = guard.evaluateAndArm(generation, pid, now, exits, remoteResetEpoch = 0L)
            if (!result.allowed) {
                // ブロック発動中のみ Provider の resetEpoch を確認し、手動リセット済みなら解除する
                val remoteEpoch = CrashGuardStore.fetchRemoteResetEpoch(app)
                if (remoteEpoch > 0L) {
                    result = guard.evaluateAndArm(generation, pid, now, exits, remoteResetEpoch = remoteEpoch)
                }
            }
            val finalResult = result
            Thread({
                val syncedEpoch = CrashGuardStore.reportHostStatus(
                    app,
                    app.packageName,
                    finalResult.blocked,
                    finalResult.crashCount,
                    finalResult.reason,
                )
                if (finalResult.allowed && syncedEpoch > 0L) {
                    val state = guard.readState()
                    if (syncedEpoch > state.resetEpoch) {
                        runCatching {
                            guard.evaluateAndArm(generation, pid, System.currentTimeMillis(), emptyList(), syncedEpoch)
                        }
                    }
                }
            }, "GameMonitorGuardReport").start()

            if (!finalResult.allowed) {
                Log.w(TAG, "CrashGuard suppressed hooks for $hostName (crashes=${finalResult.crashCount}, reason=${finalResult.reason})")
                return false
            }
            guard.scheduleHealthyTimer(pid)
            true
        }.onFailure { error ->
            Log.w(TAG, "CrashGuard evaluation failed for $hostName; continuing safely", error)
        }.getOrDefault(true)
    }

    /**
     * 1 回の IPC バッチ読み出しでキャッシュを確認し、全機能ヒットなら即座に適用する。
     * キャッシュミスがある場合はメインスレッドをブロックせず、バックグラウンド専用スレッドで
     * 1 つの LazyBridge を共有して全未キャッシュ機能を解決してから適用する。
     */
    private fun resolveFeaturesOrAsync(
        app: Application,
        apkPath: String?,
        scanners: Map<String, (DexKitBridge) -> Map<String, String>?>,
        onResolved: (Map<String, Map<String, String>?>) -> Unit,
    ) {
        val lookup = DexFeatureCache.peekCachedBatch(app, apkPath, scanners.keys.toList())
        if (lookup == null) {
            onResolved(emptyMap())
            return
        }
        if (lookup.allCached) {
            onResolved(scanners.keys.associateWith { lookup.readyBindings(it) })
            return
        }
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            if (retired) return@Thread
            val resolved = DexFeatureCache.resolveMissingWithSharedBridge(app, lookup, scanners)
            if (!retired) {
                onResolved(resolved)
            }
        }, "GameMonitorDexWorker").start()
    }

    private fun hookAppAttachOnce(hookId: String, onAttached: (Application) -> Unit) {
        val done = AtomicBoolean(false)
        runCatching {
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            hook(attach).setId(hookId).intercept { chain ->
                val result = chain.proceed()
                val app = chain.thisObject as? Application
                if (!retired && app != null && done.compareAndSet(false, true)) {
                    onAttached(app)
                }
                result
            }
        }.onFailure { Log.w(TAG, "Could not hook Application.attach ($hookId)", it) }
    }

    @Synchronized
    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = hostLoader ?: return false
        val apkPath = hostApkPath ?: hostContext?.applicationInfo?.sourceDir
        // ホットリロード時は旧世代の CrashGuard タイマーを確実に解除する
        crashGuard?.cancelHealthyTimer()
        retired = true
        deoptSession?.retire()
        deoptSession = null
        proxyDeoptSession?.retire()
        proxyDeoptSession = null
        if (processName == GpuPerformanceSettings.GOS) {
            val saved = gosPerformance?.retire() ?: arrayOf(hostContext, null)
            param.setSavedInstanceState(arrayOf(loader, saved, apkPath))
            return true
        }
        if (processName == GpuPerformanceSettings.SDHMS) {
            val saved = sdhmsGpuThermal?.retire() ?: arrayOf(hostContext, emptyArray<Any?>())
            param.setSavedInstanceState(arrayOf(loader, saved, apkPath))
            return true
        }
        param.setSavedInstanceState(arrayOf(loader, hostContext, connectedProxy, monitorSettingsEntry?.activity, apkPath))
        attached.values.forEach(GameBoosterDisplaySettings::close)
        monitorOverlay?.close()
        monitorSettingsEntry?.close()
        inGameSettings.close()
        boosterGameSession.close()
        gameMemory?.close()
        monitorCapture.retire()
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        onModuleLoaded(param)
        val state = param.savedInstanceState as? Array<*> ?: return
        val loader = state.getOrNull(0) as? ClassLoader ?: return
        if (param.processName == GpuPerformanceSettings.GOS) {
            if (!GpuPerformanceSettings.supportedOnPlatform) return
            val previous = state.getOrNull(1) as? Array<*>
            val context = previous?.getOrNull(0) as? Context ?: currentApplication()
            val apkPath = (state.getOrNull(2) as? String) ?: context?.applicationInfo?.sourceDir
            val resolved = DexFeatureCache.resolveBatch(context, apkPath, GosPerformanceHook.featureScanners)
            val performance = installGosHook(loader, apkPath, resolved) ?: return
            if (context != null) {
                performance.attach(context, previous?.getOrNull(1) as? Bundle)
                deoptSession?.scheduleCallGraph(context)
                rearmHotReloadGuard(context, param.processName)
            }
            param.oldHookHandles.forEach { it.unhook() }
            logHotReload()
            return
        }
        if (param.processName == GpuPerformanceSettings.SDHMS) {
            val previous = state.getOrNull(1) as? Array<*>
            val context = previous?.getOrNull(0) as? Context ?: currentApplication()
            val apkPath = (state.getOrNull(2) as? String) ?: context?.applicationInfo?.sourceDir
            val resolved = DexFeatureCache.resolveBatch(context, apkPath, SdhmsGpuThermalHook.featureScanners)
            val thermal = installSdhmsHook(loader, apkPath, resolved) ?: return
            thermal.reconnect(context, previous?.getOrNull(1) as? Array<*> ?: emptyArray<Any?>()) { owner ->
                deoptSession?.scheduleCallGraph(owner)
            }
            if (context != null) rearmHotReloadGuard(context, param.processName)
            param.oldHookHandles.forEach { it.unhook() }
            logHotReload()
            return
        }
        if (param.processName != DisplaySettings.GAME_BOOSTER) return
        val context = state.getOrNull(1) as? Context ?: currentApplication()
        val apkPath = (state.getOrNull(4) as? String) ?: context?.applicationInfo?.sourceDir
        val resolved = DexFeatureCache.resolveBatch(context, apkPath, gameBoosterScanners)
        startDeoptSession(loader, "game_booster")
        if (!installConnectionHook(loader, resolved[GameBoosterDexResolvers.FEATURE_TELEMETRY])) return
        installSettingsHook(loader, resolved[GameBoosterDexResolvers.FEATURE_SETTINGS])
        installWindowHook()
        inGameSettings.attachExisting()
        val openSettings = (state.getOrNull(3) as? WeakReference<*>)?.get() as? Activity
        if (openSettings != null) monitorSettingsEntry?.attach(openSettings)
        val proxy = state.getOrNull(2) as? Class<*>
        if (context != null) {
            boosterGameSession.attach(context)
            deoptSession?.scheduleCallGraph(context)
            rearmHotReloadGuard(context, param.processName)
        }
        if (context != null && proxy != null) {
            val rebound = runCatching { installRequestHook(proxy, context) }.onFailure {
                Log.w(TAG, "Waiting for Game Booster to reconnect its telemetry service", it)
            }.getOrDefault(false)
            if (!rebound) return
        }
        param.oldHookHandles.forEach { it.unhook() }
        logHotReload()
    }

    private fun rearmHotReloadGuard(context: Context, hostName: String) {
        runCatching {
            CrashGuard.forHost(context, hostName).also { guard ->
                crashGuard = guard
                guard.scheduleHealthyTimer(Process.myPid())
            }
        }
    }

    private fun currentApplication(): Application? = runCatching {
        Class.forName("android.app.ActivityThread").getDeclaredMethod("currentApplication")
            .invoke(null) as? Application
    }.getOrNull()

    private fun installGosHook(
        loader: ClassLoader,
        apkPath: String?,
        resolved: Map<String, Map<String, String>?>,
    ): GosPerformanceHook? = runCatching {
        val session = startDeoptSession(loader, "gos_performance")
        GosPerformanceHook(this).also {
            it.install(loader, resolved[GosDexResolver.FEATURE_IPM], session)
            hostLoader = loader
            hostApkPath = apkPath
            gosPerformance = it
        }
    }.onFailure { Log.w(TAG, "GOS performance hooks unavailable", it) }.getOrNull()

    private fun installSdhmsHook(
        loader: ClassLoader,
        apkPath: String?,
        resolved: Map<String, Map<String, String>?>,
    ): SdhmsGpuThermalHook? {
        if (!SdhmsGpuThermalHook.supportsDevice()) return null
        return runCatching {
            val session = startDeoptSession(loader, "sdhms_thermal")
            SdhmsGpuThermalHook(this, loader, resolved).also {
                it.install(session)
                hostLoader = loader
                hostApkPath = apkPath
                sdhmsGpuThermal = it
            }
        }.onFailure { Log.w(TAG, "SDHMS thermal hooks unavailable", it) }.getOrNull()
    }

    private fun logHotReload() {
        Log.i(TAG, "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${android.os.Process.myPid()}")
    }

    private fun installSettingsHook(loader: ClassLoader, resolved: Map<String, String>?) {
        runCatching {
            val activityName = resolved?.get("activityClass")
                ?: "${DisplaySettings.GAME_BOOSTER}.setting.ui.SettingGameBoosterMainActivity"
            val activity = loader.loadClass(activityName)
            val toolbar = loader.loadClass("androidx.appcompat.widget.Toolbar")
            val entry = GameBoosterMonitorSettings(toolbar)
            check(Activity::class.java.isAssignableFrom(activity))
            check(ViewGroup::class.java.isAssignableFrom(toolbar))
            check(toolbar.getMethod("getMenu").returnType == Menu::class.java)
            val resume = activity.getDeclaredMethod("onResume")
            check(resume.returnType == Void.TYPE && !Modifier.isStatic(resume.modifiers))
            hook(resume).setId("monitor-settings-menu").intercept { chain ->
                val result = chain.proceed()
                (chain.thisObject as? Activity)?.let(entry::attach)
                result
            }
            monitorSettingsEntry = entry
            deoptSession?.record(resume)
            deoptSession?.deoptimizeClassesSync(activity)
        }.onFailure { Log.w(TAG, "Game Booster settings hook unavailable", it) }
    }

    private fun installWindowHook() {
        runCatching {
            val addWindow = Class.forName("android.view.WindowManagerImpl")
                .getDeclaredMethod("addView", View::class.java, ViewGroup.LayoutParams::class.java)
            check(addWindow.returnType == Void.TYPE && !Modifier.isStatic(addWindow.modifiers))
            hook(addWindow).setId("monitor-capture-window").intercept { chain ->
                val result = chain.proceed()
                val params = chain.args.getOrNull(1) as? WindowManager.LayoutParams
                val view = chain.args.firstOrNull() as? View
                if (!retired && view != null) {
                    when (params?.title?.toString()) {
                        "GameBooster PerformanceMonitor" -> {
                            monitorOverlay?.onWindowAdded(view)
                            runCatching { monitorCapture.onWindowAdded(view) }
                                .onFailure { Log.w(TAG, "Could not initialize monitor capture policy", it) }
                        }
                        InGameMonitorSettings.WINDOW_TITLE -> {
                            boosterGameSession.attach(view.context)
                            inGameSettings.onWindowAdded(view)
                        }
                    }
                }
                result
            }
            deoptSession?.record(addWindow)
        }.onFailure { Log.w(TAG, "Game Booster window hook unavailable", it) }
    }

    private fun installConnectionHook(loader: ClassLoader, resolved: Map<String, String>?): Boolean {
        val booster = DisplaySettings.GAME_BOOSTER
        return runCatching {
            val managerName = resolved?.get("managerClass") ?: "$booster.data.GOSBindingManager"
            val gosInterfaceName = resolved?.get("gosInterface") ?: "com.samsung.android.game.gos.IGosService"
            val manager = loader.loadClass(managerName)
            val gosInterface = loader.loadClass(gosInterfaceName)
            check(ServiceConnection::class.java.isAssignableFrom(manager))
            check(gosInterface.isInterface && IInterface::class.java.isAssignableFrom(gosInterface))
            check(gosInterface.getMethod("requestWithJson", String::class.java, String::class.java)
                .returnType == String::class.java)
            val binderField = manager.declaredFields.single {
                it.type == gosInterface && !Modifier.isStatic(it.modifiers)
            }.apply { isAccessible = true }
            val contextField = manager.declaredFields.single {
                it.type == Context::class.java && !Modifier.isStatic(it.modifiers)
            }
                .apply { isAccessible = true }
            val connected = manager.getDeclaredMethod(
                "onServiceConnected",
                ComponentName::class.java,
                IBinder::class.java,
            )
            check(connected.returnType == Void.TYPE && !Modifier.isStatic(connected.modifiers))
            hook(connected).setId("gos-connected").intercept { chain ->
                val result = chain.proceed()
                runCatching tryInstall@{
                    val receiver = chain.thisObject ?: return@tryInstall
                    val binder = binderField.get(receiver) ?: return@tryInstall
                    val context = contextField.get(receiver) as? Context ?: return@tryInstall
                    boosterGameSession.attach(context)
                    installRequestHook(binder.javaClass, context.applicationContext)
                }.onFailure {
                    Log.w(TAG, "GOS telemetry hook unavailable", it)
                }
                result
            }
            hostLoader = loader
            deoptSession?.record(connected)
            deoptSession?.deoptimizeClassesSync(manager)
        }.onFailure {
            Log.w(TAG, "Game Booster telemetry interface unavailable", it)
        }.isSuccess
    }

    @Synchronized
    private fun installRequestHook(proxy: Class<*>, context: Context): Boolean {
        if (retired) return false
        val method = proxy.getDeclaredMethod(
            "requestWithJson",
            String::class.java,
            String::class.java,
        )
        if (method.returnType != String::class.java || Modifier.isStatic(method.modifiers)) return false
        if (method in attached) return true
        val capacity = DeviceCapacity(context)
        val displaySettings = GameBoosterDisplaySettings(context, capacity::resetCpuSample)
        val users = context.getSystemService(UserManager::class.java)
        val overlay = monitorOverlay ?: MonitorOverlay(context, monitorCapture).also { monitorOverlay = it }
        val gameRam = gameMemory ?: GameMemory(context).also { gameMemory = it }
        val monitorRequest = MonitorTelemetry.RequestClassifier()

        hook(method).setId("gos-monitor-request").intercept { chain ->
            val arguments = chain.args
            val input = arguments.getOrNull(1) as? String
            if (retired || arguments.firstOrNull() != PERF_REQUEST || input == null ||
                !monitorRequest.matches(input) || users?.isUserUnlocked != true
            ) return@intercept chain.proceed()

            val raw = chain.proceed()
            if (raw !is String || retired) return@intercept raw

            runCatching {
                val settings = displaySettings.settings()
                val showClock = overlay.supported && settings.shows(MonitorItem.GPU_CLOCK)
                val transformed = MonitorTelemetry.update(raw, capacity, settings, showClock)
                if (overlay.supported) {
                    val showPower = settings.shows(MonitorItem.BATTERY_POWER) && overlay.monitorVisible
                    val battery = if (showPower || settings.shows(MonitorItem.BATTERY_TEMPERATURE) ||
                        settings.shows(MonitorItem.BATTERY_LEVEL)
                    ) capacity.battery(includePower = showPower) else null
                    val gameRamKiB = if (settings.shows(MonitorItem.GAME_RAM) && overlay.monitorVisible) {
                        gameRam.readKiB()
                    } else null
                    overlay.submit(MonitorOverlay.Reading(settings, transformed.clockMhz, battery, gameRamKiB))
                }
                if (transformed.cpu != null && loggedCpu.compareAndSet(false, true)) {
                    val sample = transformed.cpu
                    val mode = if (sample.peakRelative) "peak-relative" else "busy time"
                    Log.i(TAG, "CPU usage active (${sample.source}, $mode): ${sample.percentage}%")
                }
                transformed.gpu?.let { sample ->
                    val previous = loggedGpuMode.get()
                    if (previous != sample.peakRelative && loggedGpuMode.compareAndSet(previous, sample.peakRelative)) {
                        val mode = if (sample.peakRelative) "peak-relative" else "busy time"
                        Log.i(TAG, "GPU driver usage active (${sample.source}, $mode): ${sample.percentage}%")
                    }
                }
                transformed.output
            }.getOrDefault(raw)
        }
        attached[method] = displaySettings
        hostContext = context
        connectedProxy = proxy
        proxyDeoptSession?.retire()
        val proxySession = newDeoptSession(proxy.classLoader ?: context.classLoader, "game_booster_proxy")
        proxyDeoptSession = proxySession
        proxySession.record(method)
        proxySession.deoptimizeClassesSync(proxy)
        proxySession.scheduleCallGraph(context)
        Log.i(TAG, "Game Booster system-monitor hook installed")
        return true
    }

    companion object {
        private const val TAG = "GalaxyGameMonitor"
        private const val PERF_REQUEST = "perf_data_simple_request"

        /** Game Booster の 2 機能を 1 回の共有 LazyBridge で一括解決するためのスキャナ定義。 */
        private val gameBoosterScanners: Map<String, (DexKitBridge) -> Map<String, String>?> = linkedMapOf(
            GameBoosterDexResolvers.FEATURE_TELEMETRY to GameBoosterDexResolvers::resolveTelemetry,
            GameBoosterDexResolvers.FEATURE_SETTINGS to GameBoosterDexResolvers::resolveSettings,
        )
    }
}

internal object MonitorTelemetry {
    data class Result(
        val output: String,
        val cpu: DeviceCapacity.CpuSample?,
        val gpu: GpuUsage.Sample?,
        val clockMhz: Int?,
    )

    private const val GPU_LOAD = "gpu_load"
    private const val CPU_LOAD = "cpu_load_total"
    private val monitorMetrics = listOf(CPU_LOAD, GPU_LOAD, "temp_lrpst", "game_fps", "gpu_utilization")

    class RequestClassifier {
        @Volatile private var lastMonitorRequest: String? = null

        fun matches(input: String): Boolean {
            // Game Booster builds the same request JSON on each telemetry tick.
            if (input == lastMonitorRequest) return true
            val matches = runCatching { isMonitorRequest(input) }.getOrDefault(false)
            if (matches) lastMonitorRequest = input
            return matches
        }
    }

    private fun isMonitorRequest(input: String): Boolean {
        val request = JSONObject(input)
        if (request.optInt("session") != -1 || request.optLong("start") >= 0 ||
            request.optLong("end") != 0L
        ) return false

        val entries = request.optJSONArray("params") ?: return false
        val keys = (0 until entries.length()).mapNotNull { entries.optJSONObject(it)?.optString("param") }
        return keys.containsAll(monitorMetrics)
    }

    fun update(
        raw: String,
        capacity: DeviceCapacity,
        settings: MonitorSettings,
        showClock: Boolean,
    ): Result {
        val reply = JSONObject(raw)
        val successful = reply.optBoolean("successful")
        val gpu = capacity.gpuReading(
            includeUsage = successful && reply.hasSamples(GPU_LOAD),
            peakRelative = settings.gpuPeakRelative,
            includeClock = showClock,
        )
        val cpu = if (successful && reply.hasSamples(CPU_LOAD)) capacity.cpuUsage(settings.peakRelative) else null
        val cpuChanged = cpu != null && reply.replaceSample(CPU_LOAD, kotlin.math.round(cpu.percentage))
        val gpuChanged = gpu.usage?.let { reply.replaceSample(GPU_LOAD, it.percentage) } == true
        return Result(if (cpuChanged || gpuChanged) reply.toString() else raw, cpu, gpu.usage, gpu.clockMhz)
    }

    private fun JSONObject.replaceSample(key: String, value: Double): Boolean {
        val old = optJSONArray(key)
        // If the existing reply already has the same single numeric sample, keep the original JSON.
        val sample = (old?.opt(0) as? Number)?.toDouble()
        if (old?.length() == 1 && sample == value) return false
        put(key, JSONArray().put(value))
        return true
    }

    private fun JSONObject.hasSamples(key: String): Boolean = (optJSONArray(key)?.length() ?: 0) > 0
}
