package net.ryuya_dev.galaxygamemonitor

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import net.ryuya_dev.galaxygamemonitor.GmuSessionPolling.Selection

/** GOS フックとは独立して Samsung のゲームサービスからゲーム状態を確認する。 */
internal class SamsungGameState(private val context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val samsung by lazy {
        runCatching {
            val type = Class.forName("com.samsung.android.game.SemGameManager")
            type.getConstructor().newInstance() to type.getMethod("isForegroundGame")
        }.getOrNull()
    }

    fun isInteractive(): Boolean = power?.isInteractive == true

    fun isActive(interactive: Boolean = isInteractive()): Boolean {
        if (!interactive) return false
        samsung?.let { (service, method) ->
            runCatching { method.invoke(service) as? Boolean }.getOrNull()?.let { return it }
        }
        return manifestGameInForeground()
    }

    @Suppress("DEPRECATION")
    private fun manifestGameInForeground(): Boolean = runCatching {
        val packageName = context.getSystemService(ActivityManager::class.java)
            ?.getRunningTasks(1)?.firstOrNull()?.topActivity?.packageName ?: return false
        val app = context.packageManager.getApplicationInfo(packageName, 0)
        app.category == ApplicationInfo.CATEGORY_GAME || app.flags and ApplicationInfo.FLAG_IS_GAME != 0
    }.getOrDefault(false)
}

/** ゲーム状態の変化時と再同期時だけ報告し、消灯中とシステム既定時は監視を止める。 */
internal class GmuSessionPolling {
    enum class Selection { UNKNOWN, SYSTEM, CONTROLLED }

    private val retry = SdhmsRetryBackoff()
    private var reportedActive: Boolean? = null
    // 設定取得や報告に失敗しても、開始を報告済みのセッションは終了通知の対象に残す。
    private var endPending = false
    var selection = Selection.UNKNOWN
        private set

    fun shouldSyncOnScreenChange(observing: Boolean): Boolean =
        !observing || selection != Selection.SYSTEM

    fun invalidateSystemSelection() {
        // 消灯中の設定変更はその場で読み込めないため、次の点灯時に再取得する。
        if (selection == Selection.SYSTEM) selection = Selection.UNKNOWN
    }

    fun sync(
        interactive: Boolean,
        refresh: Boolean,
        read: () -> Selection,
        active: () -> Boolean,
        report: (Boolean) -> Selection,
    ): Long? {
        if (refresh) retry.reset() else retry.onRetryStarted()
        if (!interactive) {
            endSession(report)
            if (selection != Selection.SYSTEM) selection = Selection.UNKNOWN
            return null
        }
        if (refresh || selection != Selection.CONTROLLED) selection = read()
        if (selection == Selection.SYSTEM) {
            endSession(report)
            retry.reset()
            return null
        }
        if (selection == Selection.UNKNOWN) return retryAfterFailure()

        val gameActive = active()
        val needsReport = refresh || reportedActive == null || reportedActive != gameActive
        if (needsReport) {
            selection = report(gameActive)
            when (selection) {
                Selection.CONTROLLED -> {
                    reportedActive = gameActive
                    endPending = gameActive
                    retry.reset()
                }
                Selection.SYSTEM -> {
                    reportedActive = null
                    endPending = false
                    retry.reset()
                    return null
                }
                Selection.UNKNOWN -> return retryAfterFailure()
            }
        }
        return if (gameActive) 2_000L else 5_000L
    }

    private fun endSession(report: (Boolean) -> Selection) {
        if (endPending) report(false)
        endPending = false
        reportedActive = null
    }

    private fun retryAfterFailure(): Long? {
        reportedActive = null
        return retry.nextDelayMs()
    }
}

/** ゲーム中だけ、受信側とヘルパーの 9 秒のタイムアウトに余裕を持って生存を通知する。 */
internal class GmuSessionHeartbeat(
    private var lastSentAtMs: Long,
    private val send: (Long) -> Boolean,
) {
    var failed = false
        private set

    fun tick(nowMs: Long) {
        if (failed || nowMs - lastSentAtMs < 4_000L) return
        failed = !send(nowMs)
        lastSentAtMs = nowMs
    }
}

internal class BoosterGameSession {
    private companion object {
        const val TAG = "GalaxyGameMonitor"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val poll = Runnable { sync() }
    private val polling = GmuSessionPolling()
    private var heartbeat: GmuSessionHeartbeat? = null
    private var context: Context? = null
    private var gameState: SamsungGameState? = null
    private var observing = false
    private var receiving = false
    @Volatile private var retired = false
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            polling.invalidateSystemSelection()
            sync(refresh = true)
        }
    }
    private val screenState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (polling.shouldSyncOnScreenChange(observing)) {
                sync(refresh = true, screenOn = intent.action == Intent.ACTION_SCREEN_ON)
            }
        }
    }

    fun attach(owner: Context) {
        if (!GpuPerformanceSettings.supportedOnPlatform) return
        handler.post {
            if (retired || context != null) return@post
            val app = owner.applicationContext ?: owner
            if (runCatching { app.getSystemService(UserManager::class.java)?.isSystemUser }.getOrNull() != true) return@post
            context = app
            gameState = SamsungGameState(app)
            sync(refresh = true)
        }
    }

    private fun observe(app: Context) {
        if (!observing) observing = runCatching {
            app.contentResolver.registerContentObserver(GpuPerformanceSettings.uri, false, observer)
        }.isSuccess
        if (!receiving) receiving = runCatching {
            val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
            app.registerReceiver(screenState, filter, Context.RECEIVER_NOT_EXPORTED)
        }.isSuccess
    }

    fun close() {
        retired = true
        handler.removeCallbacks(poll)
        handler.post {
            try {
                if (observing) runCatching { context?.contentResolver?.unregisterContentObserver(observer) }
                    .onFailure { Log.w(TAG, "Could not unregister GMU settings observer", it) }
                if (receiving) runCatching { context?.unregisterReceiver(screenState) }
                    .onFailure { Log.w(TAG, "Could not unregister screen receiver", it) }
            } finally {
                handler.removeCallbacks(poll)
                observing = false
                receiving = false
                heartbeat = null
                context = null
                gameState = null
            }
        }
    }

    private fun sync(refresh: Boolean = false, screenOn: Boolean? = null) {
        handler.removeCallbacks(poll)
        val app = context ?: return
        if (retired) return
        observe(app)
        val state = gameState ?: return
        val interactive = screenOn ?: state.isInteractive()
        val delay = polling.sync(
            interactive,
            refresh || heartbeat?.failed == true,
            read = { readSelection(app) },
            active = { state.isActive(interactive) },
            report = { active -> report(app, active) },
        )
        if (polling.selection != Selection.CONTROLLED) heartbeat = null
        if (!retired && delay != null) {
            heartbeat?.tick(SystemClock.elapsedRealtime())
            handler.postDelayed(poll, delay)
        }
    }

    private fun selection(reply: Bundle): Selection {
        val index = reply.getInt(GpuPerformanceSettings.KEY_MODE, -1)
        return when (GpuPerformanceSettings.Mode.entries.getOrNull(index)) {
            null -> Selection.UNKNOWN
            GpuPerformanceSettings.Mode.SYSTEM -> Selection.SYSTEM
            else -> Selection.CONTROLLED
        }
    }

    private fun readSelection(app: Context): Selection = runCatching {
        selection(GpuPerformanceSettings.readRemote(app))
    }.getOrDefault(Selection.UNKNOWN)

    private fun report(app: Context, active: Boolean): Selection = runCatching {
        heartbeat = null
        val args = Bundle().apply { putBoolean(GpuPerformanceSettings.KEY_GAME, active) }
        val reply = DisplaySettings.callRemote(app.contentResolver, GpuPerformanceSettings.BOOSTER_SESSION, args)
            ?: return Selection.UNKNOWN
        if (active) {
            reply.getBinder(GpuPerformanceSettings.KEY_BOOSTER_HEARTBEAT)?.let { token ->
                val messenger = Messenger(token)
                heartbeat = GmuSessionHeartbeat(SystemClock.elapsedRealtime()) { nowMs ->
                    val message = Message.obtain().apply { arg1 = nowMs.toInt() }
                    runCatching { messenger.send(message) }.isSuccess
                }
            }
        }
        if (reply.containsKey(GpuPerformanceSettings.KEY_MODE)) return selection(reply)
        // 旧版の Provider は報告への応答にモードを含めない。
        val selected = readSelection(app)
        if (active && selected == Selection.SYSTEM) report(app, false)
        selected
    }.getOrDefault(Selection.UNKNOWN)
}
