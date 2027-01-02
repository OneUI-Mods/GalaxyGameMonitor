package net.ryuya_dev.galaxygamemonitor

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import net.ryuya_dev.galaxygamemonitor.GpuPerformanceSettings.Mode
import net.ryuya_dev.galaxygamemonitor.SdhmsGpuOrphanCleanup.Status as CleanupStatus

// 対応下限はアプリと同じ。ホストの構造とドライバーの有無は機能ごとに検証する。
internal fun supportsPerformanceControls(sdk: Int): Boolean = sdk >= 36

internal fun selectedGmuMode(index: Int, supported: Boolean): Mode =
    if (supported) Mode.entries.getOrElse(index) { Mode.SYSTEM } else Mode.SYSTEM

internal object GpuPerformanceSettings {
    val supportedOnPlatform: Boolean
        get() = supportsPerformanceControls(Build.VERSION.SDK_INT)

    const val GOS = "com.samsung.android.game.gos"
    const val SDHMS = "com.sec.android.sdhms"
    const val READ = "get_gpu_performance"
    const val UPDATE = "update_gpu_performance"
    const val GOS_SESSION = "report_gos_session"
    const val SDHMS_CONFIG = "get_sdhms_config"
    const val SDHMS_SESSION = "report_sdhms_session"
    const val SDHMS_REFRESH = "refresh_sdhms_session"
    const val BOOSTER_SESSION = "report_booster_session"
    const val KEY_BYPASS = "bypass_gos_gpu_max"
    const val KEY_SDHMS = "keep_sdhms_gpu_thermal"
    const val KEY_BYPASS_CPU = "bypass_gos_cpu_max"
    const val KEY_SDHMS_CPU = "keep_sdhms_cpu_thermal"
    const val KEY_BYPASS_NPU = "bypass_gos_npu_max"
    const val KEY_SDHMS_NPU = "keep_sdhms_npu_thermal"
    const val KEY_SDHMS_TOKEN = "sdhms_token"
    const val KEY_SDHMS_CONNECTED = "sdhms_connected"
    const val KEY_SDHMS_BLOCKED = "sdhms_guard_blocked"
    const val KEY_SDHMS_CLEANUP = "sdhms_cleanup"
    const val KEY_SDHMS_MAX_MHZ = "sdhms_max_mhz"
    const val KEY_SDHMS_CPU_MAX_MHZ = "sdhms_cpu_max_mhz"
    const val KEY_SDHMS_NPU_MAX_STATE = "sdhms_npu_max_state"
    const val SDHMS_NO_REQUEST = 0
    const val SDHMS_UNKNOWN = -1
    const val KEY_GMU_SUPPORTED = "gmu_supported"
    const val KEY_MODE = "gmu_target_mode"
    const val KEY_GAME = "game_active"
    const val KEY_BOOSTER_HEARTBEAT = "booster_heartbeat"
    const val KEY_MATCHED = "gos_gpu_max_matched"
    const val KEY_MATCHED_CPU = "gos_cpu_max_matched"
    const val KEY_MATCHED_NPU = "gos_npu_max_matched"
    const val KEY_STATUS = "gmu_status"
    const val KEY_EFFECTIVE = "gmu_effective_fps"
    const val KEY_GOS_CONNECTED = "gos_connected"
    const val KEY_GOS_BLOCKED = "gos_guard_blocked"
    const val KEY_GOS_TOKEN = "gos_token"
    const val KEY_PROVIDER_TOKEN = "gpu_provider_token"
    const val KEY_GOS_MAX_MHZ = "gos_max_mhz"
    const val KEY_GOS_CPU_MAX_MHZ = "gos_cpu_max_mhz"
    const val KEY_GOS_NPU_MAX_STATE = "gos_npu_max_state"
    val uri: Uri = Uri.withAppendedPath(DisplaySettings.uri, "gpu_performance")
    val sdhmsRefreshUri: Uri = Uri.withAppendedPath(DisplaySettings.uri, "sdhms_session")
    val gosRefreshUri: Uri = Uri.withAppendedPath(DisplaySettings.uri, "gos_session")
    private val runtimeUri: Uri = Uri.withAppendedPath(uri, "runtime")

    enum class Mode(val fps: Int?, val label: Int) {
        SYSTEM(null, R.string.gmu_system),
        FPS_60(60, R.string.gmu_60),
        FPS_120(120, R.string.gmu_120),
    }

    enum class Status { IDLE, WAITING, ACTIVE, ROOT_REQUIRED, UNSUPPORTED, FAILED, BUSY }

    data class Config(
        val bypass: Boolean,
        val mode: Mode,
        val sdhms: Boolean,
        val bypassCpu: Boolean = false,
        val sdhmsCpu: Boolean = false,
        val bypassNpu: Boolean = false,
        val sdhmsNpu: Boolean = false,
    )

    private data class GosState(
        val game: Boolean,
        val matchedGpu: Boolean,
        val gpuCeiling: Int?,
        val matchedCpu: Boolean,
        val cpuCeiling: Int?,
        val matchedNpu: Boolean,
        val npuState: Int?,
    )

    private var gosState: GosState? = null
    private var gosToken: IBinder? = null
    private var deathRecipient: IBinder.DeathRecipient? = null
    private data class SdhmsState(
        val token: IBinder,
        val pid: Int,
        val gpuCeiling: Int,
        val cpuCeiling: Int,
        val npuState: Int,
    )
    private data class Cleanup(val pid: Int, val status: CleanupStatus, val checkedAtMs: Long)
    @Volatile private var cleanup: Cleanup? = null
    @Volatile private var sdhmsState: SdhmsState? = null
    private var sdhmsDeath: IBinder.DeathRecipient? = null
    private val providerToken by lazy { Binder() }

    @Synchronized
    fun reportSdhms(context: Context, pid: Int, report: Bundle) {
        if (!supportedOnPlatform) return
        val token = requireNotNull(report.getBinder(KEY_SDHMS_TOKEN))
        val previous = sdhmsState
        if (previous?.token != token) {
            val recipient = IBinder.DeathRecipient { clearSdhms(context, token) }
            if (runCatching { token.linkToDeath(recipient, 0) }.isFailure) return
            sdhmsDeath?.let { old -> runCatching { previous?.token?.unlinkToDeath(old, 0) } }
            sdhmsDeath = recipient
        }
        val next = SdhmsState(
            token = token,
            pid = pid,
            gpuCeiling = report.getInt(KEY_SDHMS_MAX_MHZ, SDHMS_UNKNOWN),
            cpuCeiling = report.getInt(KEY_SDHMS_CPU_MAX_MHZ, SDHMS_UNKNOWN),
            npuState = report.getInt(KEY_SDHMS_NPU_MAX_STATE, SDHMS_UNKNOWN),
        )
        if (previous == next) return
        sdhmsState = next
        if (previous?.pid != pid) checkOrphanedSdhmsRequests(context)
        notifyRuntimeChange(context)
    }

    @Synchronized
    private fun checkOrphanedSdhmsRequests(context: Context, force: Boolean = false) {
        if (!SdhmsGpuThermalHook.supportsDevice()) return
        val current = sdhmsState ?: return
        if (current.pid <= 0 || !current.token.isBinderAlive) return
        val previous = cleanup
        if (previous?.status == CleanupStatus.CHECKING) return
        val now = SystemClock.elapsedRealtime()
        if (previous?.pid == current.pid) {
            val shouldRecheck = force && (
                previous.status in setOf(CleanupStatus.ROOT_REQUIRED, CleanupStatus.FAILED) ||
                    now - previous.checkedAtMs >= ORPHAN_RECHECK_INTERVAL_MS
                )
            if (!shouldRecheck) return
        }
        cleanup = Cleanup(current.pid, CleanupStatus.CHECKING, now)
        Thread({
            val status = SdhmsGpuOrphanCleanup.run(context, current.pid)
            finishOrphanCheck(context, current.pid, status)
        }, "GameMonitorSdhmsCleanup").start()
    }

    @Synchronized
    private fun finishOrphanCheck(context: Context, pid: Int, status: CleanupStatus) {
        cleanup = Cleanup(pid, status, SystemClock.elapsedRealtime())
        Log.i("GalaxyGameMonitor", "SDHMS/GOS orphaned request check: $status")
        checkOrphanedSdhmsRequests(context)
        notifyRuntimeChange(context)
    }

    @Synchronized
    private fun clearSdhms(context: Context, token: IBinder) {
        if (sdhmsState?.token != token) return
        sdhmsState = null
        sdhmsDeath = null
        notifyRuntimeChange(context)
    }

    @Synchronized
    fun reportGos(context: Context, report: Bundle) {
        val token = requireNotNull(report.getBinder(KEY_GOS_TOKEN))
        val reconnected = token != gosToken
        if (reconnected) {
            val recipient = IBinder.DeathRecipient { clearGos(context, token) }
            if (runCatching { token.linkToDeath(recipient, 0) }.isFailure) return
            deathRecipient?.let { old -> runCatching { gosToken?.unlinkToDeath(old, 0) } }
            gosToken = token
            deathRecipient = recipient
        }
        val next = GosState(
            game = report.getBoolean(KEY_GAME),
            matchedGpu = report.getBoolean(KEY_MATCHED),
            gpuCeiling = report.getInt(KEY_GOS_MAX_MHZ).takeIf { it > 0 },
            matchedCpu = report.getBoolean(KEY_MATCHED_CPU),
            cpuCeiling = report.getInt(KEY_GOS_CPU_MAX_MHZ).takeIf { it > 0 },
            matchedNpu = report.getBoolean(KEY_MATCHED_NPU),
            npuState = report.getInt(KEY_GOS_NPU_MAX_STATE).takeIf { it > 0 },
        )
        if (gosState == next && !reconnected) return
        gosState = next
        // GOS プロセスが新規接続・再起動した際も死んだ GOS/SDHMS の孤児ロックを確認する
        if (reconnected) checkOrphanedSdhmsRequests(context, force = true)
        notifyRuntimeChange(context)
    }

    @Synchronized
    private fun clearGos(context: Context, token: IBinder) {
        if (gosToken != token) return
        gosToken = null
        deathRecipient = null
        gosState = null
        // GOS が予期せず終了した直後に孤児ロックが残っていないか確認する
        checkOrphanedSdhmsRequests(context, force = true)
        notifyRuntimeChange(context)
    }

    private fun preferences(context: Context) =
        DirectBootStorage.sharedPreferences(context, "gpu_performance")

    @Synchronized
    fun read(context: Context): Config = preferences(context).let {
        val bypass = it.getBoolean(KEY_BYPASS, false)
        val bypassCpu = it.getBoolean(KEY_BYPASS_CPU, false)
        val bypassNpu = it.getBoolean(KEY_BYPASS_NPU, false)
        // 他機種で保存された設定が残っていても、未対応端末では監視や上書きを開始しない。
        val mode = selectedGmuMode(it.getInt(KEY_MODE, 0), GpuHardwareReadings.device.supportsGmu)
        Config(
            bypass = bypass,
            mode = mode,
            sdhms = bypass && it.getBoolean(KEY_SDHMS, true),
            bypassCpu = bypassCpu,
            sdhmsCpu = bypassCpu && it.getBoolean(KEY_SDHMS_CPU, true),
            bypassNpu = bypassNpu,
            sdhmsNpu = bypassNpu && it.getBoolean(KEY_SDHMS_NPU, true),
        )
    }

    fun gosConfig(context: Context): Bundle = read(context).let { config ->
        Bundle().apply {
            putBoolean(KEY_BYPASS, config.bypass)
            putBoolean(KEY_BYPASS_CPU, config.bypassCpu)
            putBoolean(KEY_BYPASS_NPU, config.bypassNpu)
            putBinder(KEY_PROVIDER_TOKEN, providerToken)
        }
    }

    fun sdhmsConfig(context: Context): Bundle {
        if (!supportedOnPlatform) return Bundle.EMPTY
        val config = read(context)
        return Bundle().apply {
            putBoolean(KEY_SDHMS, config.sdhms)
            putBoolean(KEY_SDHMS_CPU, config.sdhmsCpu)
            putBoolean(KEY_SDHMS_NPU, config.sdhmsNpu)
        }
    }

    @Synchronized
    fun update(context: Context, changes: Bundle) {
        val prefs = preferences(context)
        val edit = prefs.edit()
        val before = read(context)
        if (changes.containsKey(KEY_BYPASS) || changes.containsKey(KEY_SDHMS)) {
            val bypass = changes.getBoolean(KEY_BYPASS, before.bypass)
            val override = changes.getBoolean(KEY_SDHMS).takeIf { changes.containsKey(KEY_SDHMS) }
            edit.putBoolean(KEY_BYPASS, bypass)
            edit.putBoolean(KEY_SDHMS, SdhmsGpuPolicy.afterUpdate(before.bypass, before.sdhms, bypass, override))
        }
        if (changes.containsKey(KEY_BYPASS_CPU) || changes.containsKey(KEY_SDHMS_CPU)) {
            val bypassCpu = changes.getBoolean(KEY_BYPASS_CPU, before.bypassCpu)
            val overrideCpu = changes.getBoolean(KEY_SDHMS_CPU).takeIf { changes.containsKey(KEY_SDHMS_CPU) }
            edit.putBoolean(KEY_BYPASS_CPU, bypassCpu)
            edit.putBoolean(KEY_SDHMS_CPU, SdhmsGpuPolicy.afterUpdate(before.bypassCpu, before.sdhmsCpu, bypassCpu, overrideCpu))
        }
        if (changes.containsKey(KEY_BYPASS_NPU) || changes.containsKey(KEY_SDHMS_NPU)) {
            val bypassNpu = changes.getBoolean(KEY_BYPASS_NPU, before.bypassNpu)
            val overrideNpu = changes.getBoolean(KEY_SDHMS_NPU).takeIf { changes.containsKey(KEY_SDHMS_NPU) }
            edit.putBoolean(KEY_BYPASS_NPU, bypassNpu)
            edit.putBoolean(KEY_SDHMS_NPU, SdhmsGpuPolicy.afterUpdate(before.bypassNpu, before.sdhmsNpu, bypassNpu, overrideNpu))
        }
        if (changes.containsKey(KEY_MODE)) {
            val index = changes.getInt(KEY_MODE, -1)
            require(index in Mode.entries.indices)
            edit.putInt(KEY_MODE, selectedGmuMode(index, GpuHardwareReadings.device.supportsGmu).ordinal)
        }
        edit.apply()
        notifyChange(context, uri)
    }

    @Synchronized
    private fun connectedGos(): GosState? = gosState?.takeIf { gosToken?.isBinderAlive == true }

    fun snapshot(context: Context): Bundle {
        val config = read(context)
        val state = GmuPerformanceController.state
        val gos = connectedGos()
        val sdhms = sdhmsState?.takeIf { it.token.isBinderAlive }
        val blockedHosts = CrashGuardStore.snapshotStatus(context)
            .getStringArrayList(CrashGuardStore.KEY_BLOCKED_HOSTS).orEmpty()
        return Bundle().apply {
            putBoolean(KEY_GOS_BLOCKED, GOS in blockedHosts)
            putBoolean(KEY_SDHMS_BLOCKED, SDHMS in blockedHosts)
            putBoolean(KEY_BYPASS, config.bypass)
            putBoolean(KEY_SDHMS, config.sdhms)
            putBoolean(KEY_BYPASS_CPU, config.bypassCpu)
            putBoolean(KEY_SDHMS_CPU, config.sdhmsCpu)
            putBoolean(KEY_BYPASS_NPU, config.bypassNpu)
            putBoolean(KEY_SDHMS_NPU, config.sdhmsNpu)
            putBoolean(KEY_SDHMS_CONNECTED, sdhms != null)
            sdhms?.let { session ->
                putInt(KEY_SDHMS_MAX_MHZ, session.gpuCeiling)
                putInt(KEY_SDHMS_CPU_MAX_MHZ, session.cpuCeiling)
                putInt(KEY_SDHMS_NPU_MAX_STATE, session.npuState)
                cleanup?.takeIf { it.pid == session.pid }?.let { putInt(KEY_SDHMS_CLEANUP, it.status.ordinal) }
            }
            putBoolean(KEY_GMU_SUPPORTED, GpuHardwareReadings.device.supportsGmu)
            putInt(KEY_MODE, config.mode.ordinal)
            putBoolean(KEY_GAME, state.game || gos?.game == true)
            putBoolean(KEY_MATCHED, config.bypass && gos?.matchedGpu == true)
            putBoolean(KEY_MATCHED_CPU, config.bypassCpu && gos?.matchedCpu == true)
            putBoolean(KEY_MATCHED_NPU, config.bypassNpu && gos?.matchedNpu == true)
            putBoolean(KEY_GOS_CONNECTED, gos != null)
            gos?.gpuCeiling?.let { putInt(KEY_GOS_MAX_MHZ, it) }
            gos?.cpuCeiling?.let { putInt(KEY_GOS_CPU_MAX_MHZ, it) }
            gos?.npuState?.let { putInt(KEY_GOS_NPU_MAX_STATE, it) }
            putInt(KEY_STATUS, state.status.ordinal)
            state.effective?.let { putInt(KEY_EFFECTIVE, it) }
        }
    }

    fun readRemote(context: Context, refreshSdhms: Boolean = false): Bundle {
        val resolver = context.contentResolver
        if (refreshSdhms) {
            val snapshot = runCatching { DisplaySettings.callRemote(resolver, SDHMS_REFRESH) }.getOrNull()
            if (snapshot?.containsKey(KEY_MODE) == true) return snapshot
        }
        return checkNotNull(DisplaySettings.callRemote(resolver, READ))
    }

    fun updateRemote(context: Context, changes: Bundle): Bundle =
        checkNotNull(DisplaySettings.callRemote(context.contentResolver, UPDATE, changes))

    fun registerSessionObserver(owner: Context, refreshUri: Uri, observer: ContentObserver) {
        val resolver = owner.contentResolver
        resolver.registerContentObserver(uri, false, observer)
        try {
            resolver.registerContentObserver(refreshUri, false, observer)
        } catch (error: Throwable) {
            runCatching { resolver.unregisterContentObserver(observer) }.onFailure { error.addSuppressed(it) }
            throw error
        }
    }

    fun refreshSdhms(context: Context) {
        if (!supportedOnPlatform) return
        checkOrphanedSdhmsRequests(context, force = true)
        val config = read(context)
        val anySdhms = config.sdhms || config.sdhmsCpu || config.sdhmsNpu
        if (sdhmsState?.token?.isBinderAlive != true || !anySdhms) notifyChange(context, sdhmsRefreshUri)
        if (connectedGos() == null) notifyChange(context, gosRefreshUri)
    }

    private const val ORPHAN_RECHECK_INTERVAL_MS = 5_000L

    fun notifyRuntimeChange(context: Context) = notifyChange(context, runtimeUri)

    @SuppressLint("WrongConstant")
    private fun notifyChange(context: Context, changed: Uri) {
        context.contentResolver.notifyChange(changed, null, ContentResolver.NOTIFY_UPDATE or (1 shl 15))
    }
}
