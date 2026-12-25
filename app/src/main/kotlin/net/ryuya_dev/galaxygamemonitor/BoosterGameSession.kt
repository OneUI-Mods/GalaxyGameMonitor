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
import android.os.PowerManager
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

/** 取得失敗をシステム既定と区別し、消灯後は次の点灯まで定期通信を止める。 */
internal class GmuSessionPolling {
    enum class Selection { UNKNOWN, SYSTEM, CONTROLLED }

    private val retry = SdhmsRetryBackoff()
    private var endPending = false
    var selection = Selection.UNKNOWN
        private set

    fun sync(
        interactive: Boolean,
        refresh: Boolean,
        read: () -> Selection,
        active: () -> Boolean,
        report: (Boolean) -> Selection,
    ): Long? {
        if (refresh) retry.reset() else retry.onRetryStarted()
        if (!interactive) {
            if (endPending) {
                endPending = false
                report(false)
            }
            selection = Selection.UNKNOWN
            return null
        }
        if (selection != Selection.CONTROLLED) selection = read()
        if (selection == Selection.CONTROLLED) {
            endPending = true
            selection = report(active())
        }
        if (selection == Selection.UNKNOWN) return retry.nextDelayMs()
        retry.reset()
        if (selection == Selection.SYSTEM) {
            endPending = false
            return null
        }
        return 2_000L
    }
}

internal class BoosterGameSession {
    private companion object {
        const val TAG = "GalaxyGameMonitor"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val poll = Runnable { sync() }
    private val polling = GmuSessionPolling()
    private var context: Context? = null
    private var gameState: SamsungGameState? = null
    private var observing = false
    private var receiving = false
    @Volatile private var retired = false
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = sync(refresh = true)
    }
    private val screenState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            sync(refresh = true, screenOn = intent.action == Intent.ACTION_SCREEN_ON)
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
            refresh,
            read = { readSelection(app) },
            active = { state.isActive(interactive) },
            report = { active -> report(app, active) },
        )
        if (!retired && delay != null) handler.postDelayed(poll, delay)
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
        val args = Bundle().apply { putBoolean(GpuPerformanceSettings.KEY_GAME, active) }
        val reply = DisplaySettings.callRemote(app.contentResolver, GpuPerformanceSettings.BOOSTER_SESSION, args)
            ?: return Selection.UNKNOWN
        if (reply.containsKey(GpuPerformanceSettings.KEY_MODE)) return selection(reply)
        // 旧版の Provider は報告への応答にモードを含めない。
        val selected = readSelection(app)
        if (active && selected == Selection.SYSTEM) report(app, false)
        selected
    }.getOrDefault(Selection.UNKNOWN)
}
