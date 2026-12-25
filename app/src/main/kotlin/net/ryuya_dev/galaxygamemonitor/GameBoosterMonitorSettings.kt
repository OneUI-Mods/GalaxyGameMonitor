package net.ryuya_dev.galaxygamemonitor

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.Toast
import dev.ryuya.xposedkit.snapshotKeys
import java.lang.ref.WeakReference
import java.util.WeakHashMap

private fun dismissSafely(dismiss: () -> Unit, onError: (Throwable) -> Unit) {
    runCatching(dismiss).onFailure(onError)
}

/** 破棄済みの画面で一部の解放に失敗しても、残りのダイアログとメニューを片付ける。 */
internal fun releaseUiResources(
    dismissOrder: () -> Unit,
    dismissDialog: () -> Unit,
    removeMenus: Iterable<() -> Unit>,
    onError: (Throwable) -> Unit = {},
) {
    dismissSafely(dismissOrder, onError)
    dismissSafely(dismissDialog, onError)
    for (removeMenu in removeMenus) runCatching(removeMenu).onFailure(onError)
}

internal class GameBoosterMonitorSettings(private val toolbarClass: Class<*>) {
    private val main = Handler(Looper.getMainLooper())
    private val actionId = View.generateViewId()
    private val menus = WeakHashMap<Menu, Unit>()
    @Volatile private var closed = false
    @Volatile var activity: WeakReference<Activity>? = null
        private set
    private var dialog: AlertDialog? = null
    private var orderDialog: AlertDialog? = null

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityDestroyed(screen: Activity) {
            if (activity?.get() === screen) releaseScreen()
        }

        override fun onActivityCreated(screen: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(screen: Activity) = Unit
        override fun onActivityResumed(screen: Activity) = Unit
        override fun onActivityPaused(screen: Activity) = Unit
        override fun onActivityStopped(screen: Activity) = Unit
        override fun onActivitySaveInstanceState(screen: Activity, state: Bundle) = Unit
    }

    fun attach(screen: Activity) {
        onMain {
            if (closed || screen.isDestroyed || screen.isFinishing) return@onMain
            if (activity?.get() !== screen) {
                releaseScreen()
                if (runCatching { screen.registerActivityLifecycleCallbacks(lifecycle) }.isFailure) return@onMain
                activity = WeakReference(screen)
            }
            // アクションバーのメニューは onResume 後の最初のフレームで生成される。
            val decor = screen.window.decorView
            decor.postOnAnimation { decor.post { addAction(screen) } }
        }
    }

    private fun addAction(screen: Activity) {
        if (closed || activity?.get() !== screen || screen.isDestroyed || screen.isFinishing) return
        runCatching {
            val toolbar = findToolbar(screen.window.decorView) ?: return@runCatching
            val menu = toolbarClass.getMethod("getMenu").invoke(toolbar) as? Menu ?: return@runCatching
            if (menu.findItem(actionId) != null) return@runCatching
            val strings = screen.createPackageContext(BuildConfig.APPLICATION_ID, 0).resources
            menu.add(Menu.NONE, actionId, Menu.NONE, strings.getString(R.string.monitor_settings_action))
                .setOnMenuItemClickListener {
                    open(screen)
                    true
                }.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
            menus[menu] = Unit
            Log.i(TAG, "Game Booster monitor settings action attached")
        }.onFailure { Log.w(TAG, "Game Booster monitor settings unavailable", it) }
    }

    fun close() {
        closed = true
        onMain { releaseScreen() }
    }

    private fun releaseScreen() {
        val screen = activity?.get()
        val orderPanel = orderDialog
        val settingsPanel = dialog
        orderDialog = null
        dialog = null
        activity = null
        runCatching { screen?.unregisterActivityLifecycleCallbacks(lifecycle) }
            .onFailure { Log.w(TAG, "Could not unregister settings lifecycle callbacks", it) }
        try {
            releaseUiResources(
                dismissOrder = { orderPanel?.dismiss() },
                dismissDialog = { settingsPanel?.dismiss() },
                removeMenus = menus.snapshotKeys().map { menu -> { menu.removeItem(actionId) } },
                onError = { Log.w(TAG, "Could not release Game Booster settings UI", it) },
            )
        } finally {
            menus.clear()
        }
    }

    private fun open(screen: Activity) {
        if (closed || activity?.get() !== screen || screen.isDestroyed || screen.isFinishing || dialog?.isShowing == true) return
        runCatching { showDialog(screen) }.onFailure {
            Log.w(TAG, "Unable to open monitor settings", it)
            showUnavailable(screen)
        }
    }

    private fun showDialog(screen: Activity) {
        val resources = screen.createPackageContext(BuildConfig.APPLICATION_ID, 0).resources
        val config = DisplaySettings.readRemote(screen) ?: error("Monitor settings provider unavailable")
        val content = MonitorSettingsContent.create(screen, resources, config, { save(screen, it) }) { order, save ->
            orderDialog = MonitorOrderDialog.show(screen, resources, order, save).also { panel ->
                panel.setOnDismissListener { if (orderDialog === panel) orderDialog = null }
            }
        }
        if (GpuPerformanceSettings.supportedOnPlatform) content.addView(GpuPerformanceControls(screen, resources))
        val scroll = ScrollView(screen).apply { addView(content) }
        dialog = AlertDialog.Builder(screen)
            .setTitle(resources.getString(R.string.monitor_items_heading))
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .create().also { panel ->
                panel.setOnDismissListener { if (dialog === panel) dialog = null }
                panel.show()
            }
    }

    private fun save(screen: Activity, changes: Bundle): Boolean {
        if (closed || activity?.get() !== screen) return false
        return runCatching { DisplaySettings.updateRemote(screen, changes) }.onFailure {
            Log.w(TAG, "Unable to save monitor settings", it)
            val panel = dialog
            dialog = null
            dismissSafely({ panel?.dismiss() }) { Log.w(TAG, "Could not dismiss monitor settings", it) }
            showUnavailable(screen)
        }.isSuccess
    }

    private fun showUnavailable(screen: Activity) {
        val message = runCatching {
            screen.createPackageContext(BuildConfig.APPLICATION_ID, 0).getString(R.string.monitor_settings_unavailable)
        }.getOrNull() ?: return
        Toast.makeText(screen, message, Toast.LENGTH_SHORT).show()
    }

    private fun findToolbar(view: View): View? {
        if (toolbarClass.isInstance(view) && view.isShown) return view
        if (view !is ViewGroup) return null
        for (index in 0 until view.childCount) {
            findToolbar(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post { action() }
    }

    private companion object {
        const val TAG = "GalaxyGameMonitor"
    }
}
