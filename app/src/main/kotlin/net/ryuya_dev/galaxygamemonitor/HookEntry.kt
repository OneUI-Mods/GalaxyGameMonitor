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
import android.util.Log
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import dev.ryuya.xposedkit.ProcessGuards
import dev.ryuya.xposedkit.UnlockGate
import io.github.libxposed.api.XposedInterface.HookHandle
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

/** 初回の処理とフック登録のどちらが先に完了しても、ハンドルを一度だけ解除する。 */
internal class AppAttachOnce(private val onUnhookFailure: (Throwable) -> Unit) {
    private val done = AtomicBoolean()
    private val handle = AtomicReference<HookHandle?>()

    fun registered(installed: HookHandle) {
        handle.set(installed)
        if (done.get()) unhook()
    }

    fun claim(): Boolean {
        if (!done.compareAndSet(false, true)) return false
        unhook()
        return true
    }

    private fun unhook() {
        val installed = handle.getAndSet(null) ?: return
        runCatching { installed.unhook() }.onFailure(onUnhookFailure)
    }
}

internal val CrashGuard.ArmResult.shouldReportStatus: Boolean
    get() = !allowed || crashCount != 0 || resetByGeneration || resetByEpoch

class HookEntry : XposedModule() {
    private val hotReloadGate = HotReloadGate { Log.w(TAG, "Hot reload retire action failed", it) }
    private val pendingOldHooks = PendingOldHooks { Log.w(TAG, "Failed to unhook previous generation hook", it) }
    private val retired: Boolean get() = hotReloadGate.isRetired

    // フック側の取得順は読み取りロック、requestLock、deoptLock。退避側は書き込みロックを解放してから片付ける。
    private val requestLock = Any()
    private val deoptLock = Any()
    private var processName: String? = null
    private val attached = mutableMapOf<Method, GameBoosterDisplaySettings>()
    @Volatile private var hostLoader: ClassLoader? = null
    @Volatile private var hostApkPath: String? = null
    @Volatile private var hostContext: Context? = null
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
    private var deoptSession: AutoDeoptSession? = null
    private var proxyDeoptSession: AutoDeoptSession? = null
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

    private fun currentDeoptSession() = synchronized(deoptLock) { deoptSession }

    private fun startDeoptSession(loader: ClassLoader, feature: String): AutoDeoptSession {
        val session = newDeoptSession(loader, feature)
        synchronized(deoptLock) {
            // 非同期の解決中にホットリロードが始まった場合は旧世代の解析を再開しない。
            if (retired) {
                session.retire()
            } else {
                deoptSession?.retire()
                deoptSession = session
            }
        }
        return session
    }

    private fun retireDeoptSessionIfCurrent(session: AutoDeoptSession) = synchronized(deoptLock) {
        if (deoptSession === session) {
            deoptSession = null
            session.retire()
        }
    }

    private fun retireDeoptSessions() = synchronized(deoptLock) {
        deoptSession?.retire()
        deoptSession = null
        proxyDeoptSession?.retire()
        proxyDeoptSession = null
    }

    private inline fun <T> installWithDeoptSession(
        loader: ClassLoader,
        feature: String,
        install: (AutoDeoptSession) -> T,
    ): T {
        val session = startDeoptSession(loader, feature)
        try {
            return install(session)
        } catch (error: Throwable) {
            retireDeoptSessionIfCurrent(session)
            throw error
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!ProcessGuards.isEligibleAppProcess(
                param.packageName,
                processName,
                param.isFirstPackage,
                requireMainProcess = true,
            )
        ) return
        when (param.packageName) {
            GpuPerformanceSettings.GOS, GpuPerformanceSettings.SDHMS, DisplaySettings.GAME_BOOSTER -> Unit
            else -> return
        }
        hotReloadGate.track()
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
                        val performance = installGosHook(param.classLoader, resolved)
                            ?: return@resolveFeaturesOrAsync
                        performance.attach(app)
                        currentDeoptSession()?.scheduleCallGraph(app)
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
                    val thermal = installSdhmsHook(param.classLoader, resolved)
                        ?: return@resolveFeaturesOrAsync
                    thermal.attach(app)
                    currentDeoptSession()?.scheduleCallGraph(app)
                }
            }
            return
        }
        hookAppAttachOnce("gb-dexkit-bootstrap") { app ->
            if (!checkCrashGuard(app)) return@hookAppAttachOnce
            val apkPath = app.applicationInfo.sourceDir
            hostContext = app
            hostApkPath = apkPath
            val session = startDeoptSession(param.classLoader, "game_booster")
            installWindowHook()
            // 初回の接続通知は解析中にも届くため、構造検証できる接続先はワーカー起動前に登録する。
            var connectionInstalled = false
            resolveFeaturesOrAsync(app, apkPath, gameBoosterScanners, onCacheMiss = { lookup ->
                val cached = lookup.readyBindings(GameBoosterDexResolvers.FEATURE_TELEMETRY)
                connectionInstalled = installConnectionHook(param.classLoader, cached)
            }) { resolved ->
                if (!connectionInstalled) {
                    installConnectionHook(param.classLoader, resolved[GameBoosterDexResolvers.FEATURE_TELEMETRY])
                }
                installSettingsHook(param.classLoader, resolved[GameBoosterDexResolvers.FEATURE_SETTINGS])
                session.scheduleCallGraph(app)
            }
        }
    }

    /**
     * ホスト起動時に CrashGuard を評価して監視を開始する。
     * ブロック中は対象ホストの全フック登録を抑止し、許可時は 20 秒後の healthy() タイマーを登録する。
     */
    private fun checkCrashGuard(app: Context, hotReload: Boolean = false): Boolean {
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
            if (finalResult.allowed) {
                guard.scheduleHealthyTimer(pid)
            } else {
                Log.w(TAG, "CrashGuard suppressed hooks for $hostName (crashes=${finalResult.crashCount}, reason=${finalResult.reason})")
            }
            if (!finalResult.shouldReportStatus) return@runCatching finalResult.allowed
            // 報告スレッドの起動失敗も、確定済みの抑止判定に影響させない。
            runCatching {
                Thread({
                    runCatching report@{
                        if (retired) return@report
                        val syncedEpoch = CrashGuardStore.reportHostStatus(app, app.packageName, finalResult)
                        if (finalResult.allowed && syncedEpoch > finalResult.resetEpoch && !retired) {
                            guard.syncResetEpoch(generation, pid, now, syncedEpoch)
                        }
                    }.onFailure { Log.w(TAG, "CrashGuard status sync failed for $hostName", it) }
                }, "GameMonitorGuardReport").start()
            }.onFailure { Log.w(TAG, "Could not start CrashGuard report for $hostName", it) }
            finalResult.allowed
        }.onFailure { error ->
            Log.w(TAG, "CrashGuard evaluation failed for $hostName", error)
        }.getOrDefault(!hotReload)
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
        onCacheMiss: (DexFeatureCache.BatchLookup) -> Unit = {},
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
        onCacheMiss(lookup)
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            if (retired) return@Thread
            val resolved = DexFeatureCache.resolveMissingWithSharedBridge(app, lookup, scanners, hotReloadGate)
            hotReloadGate.runOrBypass({}) { onResolved(resolved) }
        }, "GameMonitorDexWorker").start()
    }

    private fun hookAppAttachOnce(hookId: String, onAttached: (Application) -> Unit) {
        val once = AppAttachOnce { Log.w(TAG, "Could not unhook Application.attach ($hookId)", it) }
        runCatching {
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            val handle = hook(attach).setId(hookId).intercept { chain ->
                val result = chain.proceed()
                hotReloadGate.runOrBypass({}) {
                    val app = chain.thisObject as? Application
                    if (app != null && once.claim()) onAttached(app)
                }
                result
            }
            once.registered(handle)
        }.onFailure { Log.w(TAG, "Could not hook Application.attach ($hookId)", it) }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = hostLoader ?: return false
        val apkPath = hostApkPath ?: hostContext?.applicationInfo?.sourceDir
        val retiredNow = runCatching {
            hotReloadGate.tryRetire {
                when (processName) {
                    GpuPerformanceSettings.GOS -> {
                        val saved = gosPerformance?.retire() ?: arrayOf(hostContext, null)
                        param.setSavedInstanceState(arrayOf(loader, saved, apkPath))
                    }
                    GpuPerformanceSettings.SDHMS -> {
                        val saved = sdhmsGpuThermal?.retire() ?: arrayOf(hostContext, emptyArray<Any?>())
                        param.setSavedInstanceState(arrayOf(loader, saved, apkPath))
                    }
                    else -> param.setSavedInstanceState(
                        arrayOf(loader, hostContext, connectedProxy, monitorSettingsEntry?.activity, apkPath),
                    )
                }
            }
        }.onFailure { Log.w(TAG, "Could not retire host hooks", it) }.getOrDefault(false)
        if (!retiredNow) return false

        crashGuard?.cancelHealthyTimer()
        retireDeoptSessions()
        pendingOldHooks.unhookAll()
        if (processName != GpuPerformanceSettings.GOS && processName != GpuPerformanceSettings.SDHMS) {
            val displaySettingsList = synchronized(requestLock) {
                attached.values.toList().also { attached.clear() }
            }
            displaySettingsList.forEach { runCatching { it.close() } }
            runCatching { monitorOverlay?.close() }
            runCatching { monitorSettingsEntry?.close() }
            runCatching { inGameSettings.close() }
            runCatching { boosterGameSession.close() }
            runCatching { gameMemory?.close() }
            runCatching { monitorCapture.retire() }
        }
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        onModuleLoaded(param)
        pendingOldHooks.track(param.oldHookHandles)
        hotReloadGate.track()
        pendingOldHooks.unhookAfter {
            val state = param.savedInstanceState as? Array<*> ?: return@unhookAfter
            val loader = state.getOrNull(0) as? ClassLoader ?: return@unhookAfter
            val booster = param.processName == DisplaySettings.GAME_BOOSTER
            val scanners = when (param.processName) {
                GpuPerformanceSettings.GOS -> GosPerformanceHook.featureScanners
                GpuPerformanceSettings.SDHMS -> SdhmsGpuThermalHook.featureScanners
                DisplaySettings.GAME_BOOSTER -> gameBoosterScanners
                else -> return@unhookAfter
            }
            hostLoader = loader
            if (!booster && !GpuPerformanceSettings.supportedOnPlatform) return@unhookAfter
            val previous = state.getOrNull(1) as? Array<*>
            val context = (if (booster) state.getOrNull(1) else previous?.getOrNull(0)) as? Context
                ?: currentApplication() ?: return@unhookAfter
            val apkPath = state.getOrNull(if (booster) 4 else 2) as? String ?: context.applicationInfo.sourceDir
            hostContext = context
            hostApkPath = apkPath
            // 同じ PID のままでも、解析やフック登録より先に新世代の監視を永続化する。
            val allowed = hotReloadGate.runOrBypass({ false }) { checkCrashGuard(context, hotReload = true) }
            if (!allowed) return@unhookAfter
            val resolved = DexFeatureCache.resolveBatch(context, apkPath, scanners, hotReloadGate)
            hotReloadGate.runOrBypass({}) {
                if (param.processName == GpuPerformanceSettings.GOS) {
                    val performance = installGosHook(loader, resolved) ?: return@unhookAfter
                    performance.attach(context, previous?.getOrNull(1) as? Bundle)
                    currentDeoptSession()?.scheduleCallGraph(context)
                    logHotReload()
                    return@unhookAfter
                }
                if (param.processName == GpuPerformanceSettings.SDHMS) {
                    val legacyRules = previous?.getOrNull(1) as? Array<*>
                    val thermal = installSdhmsHook(loader, resolved, legacyRules) ?: return@unhookAfter
                    thermal.reconnect(context) { owner ->
                        hotReloadGate.runOrBypass({}) { currentDeoptSession()?.scheduleCallGraph(owner) }
                    }
                    logHotReload()
                    return@unhookAfter
                }
                val transaction = HookTransaction { Log.w(TAG, "Failed to roll back Game Booster hook", it) }
                try {
                    val session = startDeoptSession(loader, "game_booster")
                    transaction.addCleanup { retireDeoptSessionIfCurrent(session) }
                    val telemetry = resolved[GameBoosterDexResolvers.FEATURE_TELEMETRY]
                    val connected = installConnectionHook(loader, telemetry, transaction)
                    val settings = installSettingsHook(loader, resolved[GameBoosterDexResolvers.FEATURE_SETTINGS], transaction)
                    val window = installWindowHook(transaction)
                    if (window) {
                        transaction.addCleanup { inGameSettings.close() }
                        inGameSettings.attachExisting()
                    }
                    val openSettings = (state.getOrNull(3) as? WeakReference<*>)?.get() as? Activity
                    if (openSettings != null) monitorSettingsEntry?.attach(openSettings)
                    val proxy = state.getOrNull(2) as? Class<*>
                    if (!connected && !settings && !window && proxy == null) return@unhookAfter
                    transaction.addCleanup { boosterGameSession.close() }
                    boosterGameSession.attach(context)
                    session.scheduleCallGraph(context)
                    // 接続通知・設定メニュー・ウィンドウ監視は個別に成功したものを残す。
                    transaction.commit()
                    val rebound = proxy != null && runCatching { installRequestHook(proxy, context) }.onFailure {
                        Log.w(TAG, "Waiting for Game Booster to reconnect its telemetry service", it)
                    }.getOrDefault(false)
                    if (connected || settings || window || rebound) logHotReload()
                } finally {
                    transaction.rollback()
                }
            }
        }
    }

    private fun currentApplication(): Application? = runCatching {
        Class.forName("android.app.ActivityThread").getDeclaredMethod("currentApplication")
            .invoke(null) as? Application
    }.getOrNull()

    private fun installGosHook(
        loader: ClassLoader,
        resolved: Map<String, Map<String, String>?>,
    ): GosPerformanceHook? = runCatching {
        installWithDeoptSession(loader, "gos_performance") { session ->
            GosPerformanceHook(this).also {
                it.install(loader, resolved[GosDexResolver.FEATURE_IPM], session)
                gosPerformance = it
            }
        }
    }.onFailure { Log.w(TAG, "GOS performance hooks unavailable", it) }.getOrNull()

    private fun installSdhmsHook(
        loader: ClassLoader,
        resolved: Map<String, Map<String, String>?>,
        legacyRules: Array<*>? = null,
    ): SdhmsGpuThermalHook? {
        if (!SdhmsGpuThermalHook.supportsDevice()) return null
        return runCatching {
            installWithDeoptSession(loader, "sdhms_thermal") { session ->
                SdhmsGpuThermalHook(this, loader, resolved).also {
                    if (!legacyRules.isNullOrEmpty()) it.restoreLegacyRules(legacyRules)
                    it.install(session)
                    sdhmsGpuThermal = it
                }
            }
        }.onFailure { Log.w(TAG, "SDHMS thermal hooks unavailable", it) }.getOrNull()
    }

    private fun logHotReload() {
        Log.i(TAG, "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${android.os.Process.myPid()}")
    }

    /** 通常起動でも登録途中の失敗を巻き戻し、成功したフックだけを更新時の親に渡す。 */
    private inline fun installBoosterHook(
        parentTransaction: HookTransaction?,
        failureMessage: String,
        install: (HookTransaction) -> Unit,
    ): Boolean {
        val localTx = HookTransaction { Log.w(TAG, "Failed to roll back Game Booster hook", it) }
        return try {
            install(localTx)
            val handles = localTx.commit()
            if (parentTransaction != null) handles.forEach { parentTransaction.addHook(it) }
            true
        } catch (error: Throwable) {
            Log.w(TAG, failureMessage, error)
            false
        } finally {
            localTx.rollback()
        }
    }

    private fun installSettingsHook(
        loader: ClassLoader,
        resolved: Map<String, String>?,
        parentTransaction: HookTransaction? = null,
    ) = installBoosterHook(parentTransaction, "Game Booster settings hook unavailable") { localTx ->
        val activityName = resolved?.get("activityClass")
            ?: "${DisplaySettings.GAME_BOOSTER}.setting.ui.SettingGameBoosterMainActivity"
        val activity = loader.loadClass(activityName)
        val toolbar = loader.loadClass("androidx.appcompat.widget.Toolbar")
        check(Activity::class.java.isAssignableFrom(activity))
        check(ViewGroup::class.java.isAssignableFrom(toolbar))
        check(toolbar.getMethod("getMenu").returnType == Menu::class.java)
        val resume = activity.getDeclaredMethod("onResume")
        check(resume.returnType == Void.TYPE && !Modifier.isStatic(resume.modifiers))
        val entry = GameBoosterMonitorSettings(toolbar)
        val closeEntry = localTx.addCleanup {
            if (monitorSettingsEntry === entry) monitorSettingsEntry = null
            entry.close()
        }
        val handle = hook(resume).setId("monitor-settings-menu").intercept { chain ->
            val result = chain.proceed()
            hotReloadGate.runOrBypass({}) {
                (chain.thisObject as? Activity)?.let(entry::attach)
            }
            result
        }
        localTx.addHook(handle)
        currentDeoptSession()?.apply {
            record(resume)
            deoptimizeClassesSync(activity)
        }
        monitorSettingsEntry = entry
        parentTransaction?.addCleanup(closeEntry)
    }

    private fun installWindowHook(transaction: HookTransaction? = null) =
        installBoosterHook(transaction, "Game Booster window hook unavailable") { localTx ->
            val addWindow = Class.forName("android.view.WindowManagerImpl")
                .getDeclaredMethod("addView", View::class.java, ViewGroup.LayoutParams::class.java)
            check(addWindow.returnType == Void.TYPE && !Modifier.isStatic(addWindow.modifiers))
            val handle = hook(addWindow).setId("monitor-capture-window").intercept { chain ->
                val result = chain.proceed()
                hotReloadGate.runOrBypass<Unit>({}) {
                    val params = chain.args.getOrNull(1) as? WindowManager.LayoutParams
                    val view = chain.args.firstOrNull() as? View ?: return@runOrBypass
                    val title = params?.title
                    when {
                        title?.contentEquals("GameBooster PerformanceMonitor") == true -> {
                            monitorOverlay?.onWindowAdded(view)
                            runCatching { monitorCapture.onWindowAdded(view) }
                                .onFailure { Log.w(TAG, "Could not initialize monitor capture policy", it) }
                        }
                        title?.contentEquals(InGameMonitorSettings.WINDOW_TITLE) == true -> {
                            boosterGameSession.attach(view.context)
                            inGameSettings.onWindowAdded(view)
                        }
                    }
                }
                result
            }
            localTx.addHook(handle)
            currentDeoptSession()?.record(addWindow)
        }

    private fun installConnectionHook(
        loader: ClassLoader,
        resolved: Map<String, String>?,
        parentTransaction: HookTransaction? = null,
    ): Boolean = installBoosterHook(parentTransaction, "Game Booster telemetry interface unavailable") { localTx ->
        val managerName = resolved?.get("managerClass") ?: "${DisplaySettings.GAME_BOOSTER}.data.GOSBindingManager"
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
        }.apply { isAccessible = true }
        val connected = manager.getDeclaredMethod(
            "onServiceConnected",
            ComponentName::class.java,
            IBinder::class.java,
        )
        check(connected.returnType == Void.TYPE && !Modifier.isStatic(connected.modifiers))
        val handle = hook(connected).setId("gos-connected").intercept { chain ->
            val result = chain.proceed()
            hotReloadGate.runOrBypass({}) {
                runCatching tryInstall@{
                    val receiver = chain.thisObject ?: return@tryInstall
                    val binder = binderField.get(receiver) ?: return@tryInstall
                    val context = contextField.get(receiver) as? Context ?: return@tryInstall
                    boosterGameSession.attach(context)
                    installRequestHook(binder.javaClass, context.applicationContext)
                }.onFailure {
                    Log.w(TAG, "GOS telemetry hook unavailable", it)
                }
            }
            result
        }
        localTx.addHook(handle)
        currentDeoptSession()?.apply {
            record(connected)
            deoptimizeClassesSync(manager)
        }
    }

    private fun installRequestHook(proxy: Class<*>, context: Context): Boolean = synchronized(requestLock) {
        if (retired) return false
        val method = proxy.getDeclaredMethod(
            "requestWithJson",
            String::class.java,
            String::class.java,
        )
        if (method.returnType != String::class.java || Modifier.isStatic(method.modifiers)) return false
        if (method in attached) return true

        val transaction = HookTransaction { Log.w(TAG, "Failed to roll back telemetry hook", it) }
        try {
            val capacity = DeviceCapacity(context)
            val displaySettings = GameBoosterDisplaySettings(context, capacity::resetUsageSamples)
            transaction.addCleanup { displaySettings.close() }
            val overlay = monitorOverlay ?: MonitorOverlay(context, monitorCapture).also { created ->
                transaction.addCleanup { created.close() }
            }
            val gameRam = gameMemory ?: GameMemory(context).also { created ->
                transaction.addCleanup { created.close() }
            }
            val monitorRequest = MonitorTelemetry.RequestClassifier()
            val handle = hook(method).setId("gos-monitor-request").intercept { chain ->
                if (retired) return@intercept chain.proceed()
                val arguments = chain.args
                val input = arguments.getOrNull(1) as? String
                if (arguments.firstOrNull() != PERF_REQUEST || input == null ||
                    !monitorRequest.matches(input) || !UnlockGate.isUnlocked(context)
                ) return@intercept chain.proceed()

                val raw = chain.proceed()
                if (raw !is String) return@intercept raw
                hotReloadGate.runOrBypass({ raw }) {
                    transformMonitorResponse(raw, displaySettings, capacity, overlay, gameRam)
                }
            }
            transaction.addHook(handle)
            val proxySession = newDeoptSession(proxy.classLoader ?: context.classLoader, "game_booster_proxy")
            transaction.addCleanup { proxySession.retire() }
            proxySession.record(method)
            proxySession.deoptimizeClassesSync(proxy)
            proxySession.scheduleCallGraph(context)

            // 失敗したプロキシを登録済みにせず、既存の共有資源は再接続時にも使い続ける。
            synchronized(deoptLock) {
                proxyDeoptSession?.retire()
                proxyDeoptSession = proxySession
            }
            attached[method] = displaySettings
            monitorOverlay = overlay
            gameMemory = gameRam
            hostContext = context
            connectedProxy = proxy
            transaction.commit()
            Log.i(TAG, "Game Booster system-monitor hook installed")
            true
        } finally {
            transaction.rollback()
        }
    }

    private fun transformMonitorResponse(
        raw: String,
        displaySettings: GameBoosterDisplaySettings,
        capacity: DeviceCapacity,
        overlay: MonitorOverlay,
        gameRam: GameMemory,
    ): String = runCatching {
        val settings = displaySettings.settings()
        val transformed = MonitorTelemetry.update(raw, capacity, settings, customLayout = overlay.supported)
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
            // Game Booster は計測のたびに同じ要求の JSON を組み立てる。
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
        customLayout: Boolean,
    ): Result {
        val showCpu = !customLayout || settings.shows(MonitorItem.CPU)
        val showGpu = !customLayout || settings.shows(MonitorItem.GPU)
        val showClock = customLayout && settings.shows(MonitorItem.GPU_CLOCK)
        val reply = if (showCpu || showGpu) JSONObject(raw).takeIf { it.optBoolean("successful") } else null
        val useGpu = showGpu && reply?.hasSamples(GPU_LOAD) == true
        val gpu = if (useGpu || showClock) capacity.gpuReading(useGpu, settings.gpuPeakRelative, showClock) else null
        val cpu = if (showCpu && reply?.hasSamples(CPU_LOAD) == true) capacity.cpuUsage(settings.peakRelative) else null
        val cpuChanged = cpu != null && reply?.replaceSample(CPU_LOAD, kotlin.math.round(cpu.percentage)) == true
        val gpuChanged = gpu?.usage?.let { reply?.replaceSample(GPU_LOAD, it.percentage) } == true
        return Result(if (cpuChanged || gpuChanged) reply.toString() else raw, cpu, gpu?.usage, gpu?.clockMhz)
    }

    private fun JSONObject.replaceSample(key: String, value: Double): Boolean {
        val old = optJSONArray(key)
        // 応答に同じ数値が一つだけある場合は元の JSON を維持する。
        val sample = (old?.opt(0) as? Number)?.toDouble()
        if (old?.length() == 1 && sample == value) return false
        put(key, JSONArray().put(value))
        return true
    }

    private fun JSONObject.hasSamples(key: String): Boolean = (optJSONArray(key)?.length() ?: 0) > 0
}
