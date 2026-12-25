package net.ryuya_dev.galaxygamemonitor

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import dev.ryuya.xposedkit.CrashGuardPolicy
import dev.ryuya.xposedkit.CrashGuardState
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SDHMS / GOS / Game Booster 向けの軽量クラッシュ保護（CrashGuard）。
 * ホスト側の DE ストレージ専用サブディレクトリへ FileChannel.lock() + fd.sync() + 原子リネームで同期保存し、
 * ApplicationExitInfo および起動後 20 秒の healthy() 未到達により 600 秒以内の 3 回連続クラッシュを検知して
 * 対象ホストのフック登録を自動抑止する。
 */
internal class CrashGuard(
    private val storeDir: File,
    private val processName: String,
    private val healthyDelayMs: Long = HEALTHY_DELAY_MS,
    private val windowMs: Long = WINDOW_MS,
    private val maxCrashes: Int = MAX_CRASHES,
) {
    /** 世代判定に使用するモジュール・ホスト・OS のバージョン情報。 */
    internal data class Generation(
        val moduleVersion: Int,
        val hostVersion: Long,
        val buildFingerprint: String,
    )

    /** ApplicationExitInfo のテスト可能な軽量表現。 */
    internal data class ExitRecord(
        val pid: Int,
        val reason: Int,
        val importance: Int,
        val timestampMs: Long,
    )

    /** 永続化される保護状態。 */
    internal data class GuardState(
        val moduleVersion: Int = 0,
        val hostVersion: Long = -1L,
        val buildFingerprint: String = "",
        val resetEpoch: Long = 0L,
        val blocked: Boolean = false,
        val blockReason: String = "",
        val inFlight: Boolean = false,
        val inFlightPid: Int = 0,
        val inFlightAtMs: Long = 0L,
        val lastExitTimestamp: Long = 0L,
        val crashTimestamps: List<Long> = emptyList(),
    ) {
        val hasGeneration: Boolean get() = moduleVersion > 0 || buildFingerprint.isNotEmpty()
    }

    /** 起動時チェック＋arm の結果。 */
    internal data class ArmResult(
        val allowed: Boolean,
        val blocked: Boolean,
        val crashCount: Int,
        val reason: String,
        val resetEpoch: Long,
        val resetByGeneration: Boolean = false,
        val resetByEpoch: Boolean = false,
    )

    private val sanitizedProcess = sanitizeProcessName(processName)
    private val guardFile = File(storeDir, "guard_$sanitizedProcess.properties")
    private val tempFile = File(storeDir, "guard_$sanitizedProcess.properties.tmp")
    private val lockFile = File(storeDir, "guard_$sanitizedProcess.lock")

    // ホットリロードでクラスローダーが異なっても、同じファイルの操作を VM 内で直列化する。
    private val processLock = lockFile.absolutePath.intern()

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val timerCancelled = AtomicBoolean(false)
    @Volatile private var healthyRunnable: Runnable? = null

    private fun scopeSignature(generation: Generation): String =
        "${generation.buildFingerprint}|$processName|${generation.hostVersion}"

    private fun GuardState.healthy(
        generation: Generation = Generation(moduleVersion, hostVersion, buildFingerprint),
        epoch: Long = resetEpoch,
    ): GuardState {
        val healthy = CrashGuardPolicy.evaluateHealthy(generation.moduleVersion, scopeSignature(generation), epoch)
        return copy(
            moduleVersion = healthy.moduleVersion,
            hostVersion = generation.hostVersion,
            buildFingerprint = generation.buildFingerprint,
            resetEpoch = healthy.resetEpoch,
            blocked = healthy.disabled,
            inFlight = false,
            crashTimestamps = emptyList(),
        )
    }

    /**
     * 前回終了理由および未到達状態を評価し、許容される場合のみ現在 PID を inFlight として同期保存する。
     */
    fun evaluateAndArm(
        generation: Generation,
        currentPid: Int,
        nowMs: Long,
        exits: List<ExitRecord>,
        remoteResetEpoch: Long = 0L,
    ): ArmResult = withFileLock {
        val saved = readStateUnlocked()
        var state = saved
        var resetByGeneration = false
        var resetByEpoch = false

        // モジュール版・ホスト版・OS フィンガープリントのいずれかが変化した場合は保護状態を自動解除する
        if (state.hasGeneration && (
                state.moduleVersion != generation.moduleVersion ||
                    state.hostVersion != generation.hostVersion ||
                    state.buildFingerprint != generation.buildFingerprint
                )
        ) {
            state = GuardState(lastExitTimestamp = maxExitTimestamp(exits, nowMs))
                .healthy(generation, maxOf(state.resetEpoch, remoteResetEpoch))
            resetByGeneration = true
        } else if (!state.hasGeneration) {
            state = state.copy(
                moduleVersion = generation.moduleVersion,
                hostVersion = generation.hostVersion,
                buildFingerprint = generation.buildFingerprint,
                resetEpoch = maxOf(state.resetEpoch, remoteResetEpoch),
            )
        }

        // アプリ UI からの手動リセット（resetEpoch 更新）を検知した場合は世代情報を維持したまま解除する
        if (remoteResetEpoch > state.resetEpoch) {
            state = GuardState(
                lastExitTimestamp = maxOf(state.lastExitTimestamp, maxExitTimestamp(exits, nowMs)),
            ).healthy(generation, remoteResetEpoch)
            resetByEpoch = true
        }

        // 既にブロック中の場合はそのまま抑止を維持する
        if (state.blocked) {
            if (state != saved) writeStateUnlocked(state)
            return@withFileLock ArmResult(
                allowed = false,
                blocked = true,
                crashCount = state.crashTimestamps.size,
                reason = state.blockReason,
                resetEpoch = state.resetEpoch,
                resetByGeneration = resetByGeneration,
                resetByEpoch = resetByEpoch,
            )
        }

        // 前回 PID の終了情報および healthy() 未到達を評価する
        val newerExits = exits.filter { it.timestampMs > state.lastExitTimestamp }
        var crashReason: String? = null
        var crashTimeMs = nowMs

        if (state.inFlightPid > 0 && state.inFlightPid != currentPid) {
            val prevExit = newerExits.firstOrNull { it.pid == state.inFlightPid }
            if (state.inFlight) {
                // healthy() 未到達でプロセスが終了した場合
                if (prevExit != null) {
                    if (isCrashExit(prevExit)) {
                        crashReason = "exit_reason_${prevExit.reason}"
                        crashTimeMs = prevExit.timestampMs.takeIf { it in 1L..nowMs } ?: nowMs
                    } else if (!isBenignExit(prevExit)) {
                        crashReason = "unhealthy_exit_${prevExit.reason}"
                        crashTimeMs = prevExit.timestampMs.takeIf { it in 1L..nowMs } ?: nowMs
                    }
                } else {
                    crashReason = "unhealthy_previous_pid"
                }
            } else if (prevExit != null && isCrashExit(prevExit)) {
                // healthy() 到達後であっても前回 PID がクラッシュ/フォアグラウンド ANR で終了した場合は計上する
                crashReason = "runtime_crash_${prevExit.reason}"
                crashTimeMs = prevExit.timestampMs.takeIf { it in 1L..nowMs } ?: nowMs
            }
        }

        val updatedExitTs = maxOf(
            state.lastExitTimestamp,
            newerExits.maxOfOrNull { it.timestampMs } ?: 0L,
        )

        // 個々の終了時刻を保持し、期間外になった分だけを判定前に除外する。
        val activeWindow = state.crashTimestamps.filter { ts -> ts <= nowMs && (nowMs - ts) <= windowMs }
        val timestamps: List<Long>
        val shouldBlock: Boolean
        if (crashReason != null) {
            val signature = scopeSignature(generation)
            val (_, next) = CrashGuardPolicy.evaluateBegin(
                CrashGuardState(
                    moduleVersion = state.moduleVersion,
                    scopeSignature = signature,
                    strikes = activeWindow.size,
                    disabled = false,
                    resetEpoch = state.resetEpoch,
                    lastAttemptAtMs = activeWindow.lastOrNull() ?: 0L,
                    windowStartAtMs = activeWindow.firstOrNull() ?: 0L,
                ),
                moduleVersion = state.moduleVersion,
                scopeSignature = signature,
                resetEpoch = state.resetEpoch,
                nowMs = nowMs,
                maxStrikes = maxCrashes,
                strikeWindowMs = windowMs,
            )
            // 前回のクラッシュは既に確定しているため、上限に達した今回の起動から抑止する。
            timestamps = (activeWindow + crashTimeMs).takeLast(next.strikes)
            shouldBlock = next.disabled
        } else {
            timestamps = activeWindow
            shouldBlock = activeWindow.size >= maxCrashes
        }

        if (shouldBlock) {
            val finalReason = crashReason ?: state.blockReason.ifEmpty { "consecutive_crashes" }
            val blockedState = state.copy(
                blocked = true,
                blockReason = finalReason,
                inFlight = false,
                inFlightPid = currentPid,
                inFlightAtMs = nowMs,
                lastExitTimestamp = updatedExitTs,
                crashTimestamps = timestamps.takeLast(maxCrashes),
            )
            writeStateUnlocked(blockedState)
            return@withFileLock ArmResult(
                allowed = false,
                blocked = true,
                crashCount = blockedState.crashTimestamps.size,
                reason = finalReason,
                resetEpoch = state.resetEpoch,
                resetByGeneration = resetByGeneration,
                resetByEpoch = resetByEpoch,
            )
        }

        val armedState = state.copy(
            blocked = false,
            blockReason = "",
            inFlight = true,
            inFlightPid = currentPid,
            inFlightAtMs = nowMs,
            lastExitTimestamp = updatedExitTs,
            crashTimestamps = timestamps,
        )
        writeStateUnlocked(armedState)
        ArmResult(
            allowed = true,
            blocked = false,
            crashCount = armedState.crashTimestamps.size,
            reason = crashReason.orEmpty(),
            resetEpoch = state.resetEpoch,
            resetByGeneration = resetByGeneration,
            resetByEpoch = resetByEpoch,
        )
    }

    /** 遅れて届いたリセット通知で別の起動や新世代の監視を上書きしない。 */
    fun syncResetEpoch(generation: Generation, pid: Int, startedAt: Long, epoch: Long) = withFileLock {
        val state = readStateUnlocked()
        if (timerCancelled.get() || state.blocked || state.resetEpoch >= epoch ||
            state.inFlightPid != pid || state.inFlightAtMs != startedAt ||
            state.moduleVersion != generation.moduleVersion || state.hostVersion != generation.hostVersion ||
            state.buildFingerprint != generation.buildFingerprint
        ) return@withFileLock
        writeStateUnlocked(state.copy(resetEpoch = epoch, crashTimestamps = emptyList()))
    }

    /** 起動後 20 秒の安定稼働を確認した際に inFlight 状態と連続クラッシュ履歴を解除する。 */
    fun markHealthy(currentPid: Int): Boolean = withFileLock {
        val state = readStateUnlocked()
        if (timerCancelled.get() || state.blocked || state.inFlightPid != currentPid) return@withFileLock false
        writeStateUnlocked(state.healthy())
        true
    }

    /** ホットリロード時など、旧世代の healthy() タイマーを確実に解除する。 */
    fun cancelHealthyTimer() {
        timerCancelled.set(true)
        healthyRunnable?.let { runnable ->
            runCatching { mainHandler.removeCallbacks(runnable) }
        }
        healthyRunnable = null
    }

    /** 起動後 20 秒後にバックグラウンドスレッドで markHealthy() を実行するタイマーを登録する。 */
    fun scheduleHealthyTimer(currentPid: Int = Process.myPid()) {
        cancelHealthyTimer()
        timerCancelled.set(false)
        val task = Runnable {
            if (timerCancelled.get()) return@Runnable
            Thread({
                if (timerCancelled.get()) return@Thread
                runCatching {
                    if (markHealthy(currentPid)) {
                        Log.i(TAG, "CrashGuard marked healthy for $processName (pid=$currentPid)")
                    }
                }.onFailure { error ->
                    Log.w(TAG, "CrashGuard markHealthy failed for $processName", error)
                }
            }, "GameMonitorGuardHealthy").start()
        }
        healthyRunnable = task
        mainHandler.postDelayed(task, healthyDelayMs)
    }

    /** テスト・診断用に現在の保存状態を読み取る。 */
    internal fun readState(): GuardState = withFileLock { readStateUnlocked() }

    private fun <T> withFileLock(block: () -> T): T = synchronized(processLock) {
        if (!storeDir.exists()) {
            storeDir.mkdirs()
        }
        RandomAccessFile(lockFile, "rw").use { raf ->
            raf.channel.use { channel ->
                channel.lock().use {
                    block()
                }
            }
        }
    }

    private fun readStateUnlocked(): GuardState {
        if (!guardFile.isFile) return GuardState()
        val props = Properties()
        return runCatching {
            FileInputStream(guardFile).use { input -> props.load(input) }
            val timestamps = props.getProperty(PROP_CRASH_TIMESTAMPS, "")
                .split(',')
                .mapNotNull { it.trim().toLongOrNull() }
            GuardState(
                moduleVersion = props.getProperty(PROP_MODULE_VERSION)?.toIntOrNull() ?: 0,
                hostVersion = props.getProperty(PROP_HOST_VERSION)?.toLongOrNull() ?: -1L,
                buildFingerprint = props.getProperty(PROP_BUILD_FINGERPRINT, ""),
                resetEpoch = props.getProperty(PROP_RESET_EPOCH)?.toLongOrNull() ?: 0L,
                blocked = props.getProperty(PROP_BLOCKED)?.toBooleanStrictOrNull() ?: false,
                blockReason = props.getProperty(PROP_BLOCK_REASON, ""),
                inFlight = props.getProperty(PROP_IN_FLIGHT)?.toBooleanStrictOrNull() ?: false,
                inFlightPid = props.getProperty(PROP_IN_FLIGHT_PID)?.toIntOrNull() ?: 0,
                inFlightAtMs = props.getProperty(PROP_IN_FLIGHT_AT_MS)?.toLongOrNull() ?: 0L,
                lastExitTimestamp = props.getProperty(PROP_LAST_EXIT_TIMESTAMP)?.toLongOrNull() ?: 0L,
                crashTimestamps = timestamps,
            )
        }.getOrDefault(GuardState())
    }

    private fun writeStateUnlocked(state: GuardState) {
        if (!storeDir.exists()) {
            storeDir.mkdirs()
        }
        val props = Properties().apply {
            setProperty(PROP_MODULE_VERSION, state.moduleVersion.toString())
            setProperty(PROP_HOST_VERSION, state.hostVersion.toString())
            setProperty(PROP_BUILD_FINGERPRINT, state.buildFingerprint)
            setProperty(PROP_RESET_EPOCH, state.resetEpoch.toString())
            setProperty(PROP_BLOCKED, state.blocked.toString())
            setProperty(PROP_BLOCK_REASON, state.blockReason)
            setProperty(PROP_IN_FLIGHT, state.inFlight.toString())
            setProperty(PROP_IN_FLIGHT_PID, state.inFlightPid.toString())
            setProperty(PROP_IN_FLIGHT_AT_MS, state.inFlightAtMs.toString())
            setProperty(PROP_LAST_EXIT_TIMESTAMP, state.lastExitTimestamp.toString())
            setProperty(PROP_CRASH_TIMESTAMPS, state.crashTimestamps.joinToString(","))
        }
        FileOutputStream(tempFile).use { output ->
            props.store(output, null)
            output.flush()
            output.fd.sync()
        }
        try {
            Files.move(
                tempFile.toPath(),
                guardFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            if (!tempFile.renameTo(guardFile)) {
                Files.move(tempFile.toPath(), guardFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    companion object {
        private const val TAG = "GalaxyGameMonitor"
        internal const val GUARD_SUBDIR = "galaxygamemonitor_guard"
        internal const val HEALTHY_DELAY_MS = 20_000L
        internal const val WINDOW_MS = CrashGuardPolicy.DEFAULT_STRIKE_WINDOW_MS
        internal const val MAX_CRASHES = CrashGuardPolicy.DEFAULT_MAX_STRIKES

        private const val PROP_MODULE_VERSION = "module_version"
        private const val PROP_HOST_VERSION = "host_version"
        private const val PROP_BUILD_FINGERPRINT = "build_fingerprint"
        private const val PROP_RESET_EPOCH = "reset_epoch"
        private const val PROP_BLOCKED = "blocked"
        private const val PROP_BLOCK_REASON = "block_reason"
        private const val PROP_IN_FLIGHT = "in_flight"
        private const val PROP_IN_FLIGHT_PID = "in_flight_pid"
        private const val PROP_IN_FLIGHT_AT_MS = "in_flight_at_ms"
        private const val PROP_LAST_EXIT_TIMESTAMP = "last_exit_timestamp"
        private const val PROP_CRASH_TIMESTAMPS = "crash_timestamps"

        /** ホストの DE ストレージ専用サブディレクトリを使用して CrashGuard を生成する。 */
        fun forHost(context: Context, processName: String): CrashGuard {
            val deContext = DirectBootStorage.deviceProtectedContext(context)
            val guardDir = File(deContext.filesDir, GUARD_SUBDIR)
            return CrashGuard(guardDir, processName)
        }

        /** ホストプロセスから ApplicationExitInfo の履歴を収集する。 */
        fun collectExitRecords(context: Context): List<ExitRecord> = runCatching {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 16).map { info ->
                ExitRecord(
                    pid = info.pid,
                    reason = info.reason,
                    importance = info.importance,
                    timestampMs = info.timestamp,
                )
            }
        }.getOrDefault(emptyList())

        /** 現在のホスト・モジュール・OS の世代情報を取得する。 */
        fun currentGeneration(context: Context): Generation {
            val hostVersion = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
            }.getOrDefault(-1L)
            return Generation(
                moduleVersion = BuildConfig.VERSION_CODE,
                hostVersion = hostVersion,
                buildFingerprint = Build.FINGERPRINT.orEmpty(),
            )
        }

        /** クラッシュまたはフォアグラウンド ANR とみなす終了理由か判定する。 */
        internal fun isCrashExit(record: ExitRecord): Boolean = when (record.reason) {
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            -> true
            ApplicationExitInfo.REASON_ANR ->
                record.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
            else -> false
        }

        /** 通常の終了・ユーザー停止・メモリ不足など、モジュール起因でない正常終了か判定する。 */
        internal fun isBenignExit(record: ExitRecord): Boolean = when (record.reason) {
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_FREEZER,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            -> true
            ApplicationExitInfo.REASON_ANR ->
                record.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
            else -> false
        }

        internal fun sanitizeProcessName(processName: String): String =
            processName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "default" }

        private fun maxExitTimestamp(exits: List<ExitRecord>, fallback: Long): Long =
            exits.maxOfOrNull { it.timestampMs } ?: fallback
    }
}

/**
 * DisplaySettingsProvider（DE ストレージ）側で全対象ホストのブロック状態と手動リセットエポックを管理するストア。
 * すべての更新は commit() で同期永続化する。
 */
internal object CrashGuardStore {
    const val METHOD_SYNC = "crash_guard_sync"
    const val METHOD_STATUS = "crash_guard_status"
    const val METHOD_RESET = "crash_guard_reset"

    const val KEY_HOST_PACKAGE = "guard_host_package"
    const val KEY_BLOCKED = "guard_blocked"
    const val KEY_CRASH_COUNT = "guard_crash_count"
    const val KEY_REASON = "guard_reason"
    const val KEY_RESET_SAVED = "guard_reset_saved"
    const val KEY_RESET_EPOCH = "guard_reset_epoch"
    const val KEY_BLOCKED_HOSTS = "guard_blocked_hosts"

    private const val PREFS_NAME = "crash_guard_provider"
    private const val PREF_RESET_EPOCH = "reset_epoch"

    val managedHosts = listOf(
        GpuPerformanceSettings.SDHMS,
        GpuPerformanceSettings.GOS,
        DisplaySettings.GAME_BOOSTER,
    )

    /** ホスト側：Provider から最新 resetEpoch を取得する（軽量 IPC）。 */
    fun fetchRemoteResetEpoch(context: Context): Long = runCatching {
        val reply = DisplaySettings.callRemote(context.contentResolver, METHOD_STATUS)
        reply?.getLong(KEY_RESET_EPOCH, 0L) ?: 0L
    }.getOrDefault(0L)

    /** ホスト側：自身のブロック状態・クラッシュ件数を Provider へ通知し、最新 resetEpoch を受け取る。 */
    fun reportHostStatus(context: Context, hostPackage: String, result: CrashGuard.ArmResult): Long =
        runCatching {
            val reply = DisplaySettings.callRemote(
                context.contentResolver,
                METHOD_SYNC,
                Bundle().apply {
                    putString(KEY_HOST_PACKAGE, hostPackage)
                    putBoolean(KEY_BLOCKED, result.blocked)
                    putInt(KEY_CRASH_COUNT, result.crashCount)
                    putString(KEY_REASON, result.reason)
                    putLong(KEY_RESET_EPOCH, result.resetEpoch)
                },
            )
            reply?.getLong(KEY_RESET_EPOCH, 0L) ?: 0L
        }.getOrDefault(0L)

    internal fun acceptsReport(reportEpoch: Long, currentEpoch: Long): Boolean = reportEpoch >= currentEpoch

    /** Provider 側：ホストからの状態報告を DE ストレージへ同期保存する。 */
    @Synchronized
    fun recordHostReport(
        context: Context,
        hostPackage: String,
        blocked: Boolean,
        crashCount: Int,
        reason: String,
        reportEpoch: Long,
    ): Bundle {
        val prefs = DirectBootStorage.sharedPreferences(context, PREFS_NAME)
        val epoch = prefs.getLong(PREF_RESET_EPOCH, 0L)
        val reply = Bundle().apply { putLong(KEY_RESET_EPOCH, epoch) }
        if (!acceptsReport(reportEpoch, epoch)) return reply
        if (prefs.getBoolean(blockedKey(hostPackage), false) == blocked &&
            prefs.getInt(countKey(hostPackage), 0) == crashCount &&
            prefs.getString(reasonKey(hostPackage), "").orEmpty() == reason
        ) return reply
        prefs.edit()
            .putBoolean(blockedKey(hostPackage), blocked)
            .putInt(countKey(hostPackage), crashCount)
            .putString(reasonKey(hostPackage), reason)
            .commit()
        return reply
    }

    /** Provider 側：全対象ホストの保護状態サマリーと最新 resetEpoch を返す。 */
    @Synchronized
    fun snapshotStatus(context: Context): Bundle {
        val prefs = DirectBootStorage.sharedPreferences(context, PREFS_NAME)
        val blockedHosts = ArrayList<String>()
        for (host in managedHosts) {
            if (prefs.getBoolean(blockedKey(host), false)) {
                blockedHosts.add(host)
            }
        }
        return Bundle().apply {
            putLong(KEY_RESET_EPOCH, prefs.getLong(PREF_RESET_EPOCH, 0L))
            putStringArrayList(KEY_BLOCKED_HOSTS, blockedHosts)
        }
    }

    /** Provider / UI 側：resetEpoch をインクリメントし、全ホストのブロック状態表示を同期クリアする。 */
    @Synchronized
    fun resetAll(context: Context): Bundle {
        val prefs = DirectBootStorage.sharedPreferences(context, PREFS_NAME)
        val saved = resetPreferences(prefs)
        if (saved) {
            runCatching { GpuPerformanceSettings.notifyRuntimeChange(context) }
                .onFailure { Log.w("GalaxyGameMonitor", "Could not notify crash guard reset", it) }
        }
        return snapshotStatus(context).apply { putBoolean(KEY_RESET_SAVED, saved) }
    }

    internal fun resetPreferences(prefs: SharedPreferences): Boolean {
        val previous = prefs.all
        val nextEpoch = prefs.getLong(PREF_RESET_EPOCH, 0L) + 1L
        val edit = prefs.edit().putLong(PREF_RESET_EPOCH, nextEpoch)
        for (host in managedHosts) {
            edit.putBoolean(blockedKey(host), false)
            edit.putInt(countKey(host), 0)
            edit.remove(reasonKey(host))
        }
        if (runCatching { edit.commit() }.getOrDefault(false)) return true

        // 保存失敗時にもメモリ上の値は変更されるため、対象キーだけを元に戻す。
        val restore = prefs.edit()
        fun undo(key: String) {
            when (val value = previous[key]) {
                is Long -> restore.putLong(key, value)
                is Boolean -> restore.putBoolean(key, value)
                is Int -> restore.putInt(key, value)
                is String -> restore.putString(key, value)
                else -> restore.remove(key)
            }
        }
        undo(PREF_RESET_EPOCH)
        for (host in managedHosts) {
            undo(blockedKey(host))
            undo(countKey(host))
            undo(reasonKey(host))
        }
        restore.apply()
        return false
    }

    private fun blockedKey(host: String) = "blocked_$host"
    private fun countKey(host: String) = "count_$host"
    private fun reasonKey(host: String) = "reason_$host"
}
