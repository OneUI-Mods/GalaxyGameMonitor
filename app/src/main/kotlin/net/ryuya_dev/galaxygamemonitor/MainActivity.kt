package net.ryuya_dev.galaxygamemonitor

import android.content.res.Configuration
import android.os.Bundle
import android.os.UserManager
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textview.MaterialTextView

class MainActivity : AppCompatActivity() {
    private var refreshSettings: (() -> Unit)? = null

    override fun onResume() {
        super.onResume()
        refreshSettings?.invoke()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (isMaterialYouEnabled(this)) DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindMaterialYouCard()
        findViewById<android.view.View>(R.id.license_documents).setOnClickListener { LicenseDocuments.show(this) }
        val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val lightBackground = nightMode != Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBackground
            isAppearanceLightNavigationBars = lightBackground
        }
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val config = resources.configuration
        val twoColumns = config.screenWidthDp >= 560
        // 横長の画面で行が長くなりすぎないよう本文の幅を制限する。
        val gutter = dp(maxOf(20, (config.screenWidthDp - if (twoColumns) 960 else 640) / 2))
        val contentColumn = findViewById<LinearLayout>(R.id.content_column)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.settings_screen)) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            // 上端はステータスバーを避け、下端はジェスチャーバーの上までスクロールできるようにする。
            view.setPadding(insets.left, insets.top, insets.right, 0)
            contentColumn.setPaddingRelative(gutter, dp(20), gutter, dp(32) + insets.bottom)
            windowInsets
        }
        if (twoColumns) {
            findViewById<LinearLayout>(R.id.section_columns).orientation = LinearLayout.HORIZONTAL
            findViewById<View>(R.id.section_column_primary).layoutParams =
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) }
            findViewById<View>(R.id.section_column_secondary).layoutParams =
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
        }
        if (config.fontScale >= 1.3f || config.screenWidthDp < 340) {
            // 文字が大きい場合はボタンを縦に並べ、ラベルを読みやすくする。
            findViewById<LinearLayout>(R.id.quick_actions).orientation = LinearLayout.VERTICAL
            findViewById<View>(R.id.gpu_performance_button).layoutParams =
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            findViewById<View>(R.id.reload_game_booster).layoutParams =
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        val gpuPerformance = findViewById<MaterialButton>(R.id.gpu_performance_button)
        if (GpuPerformanceSettings.supportedOnPlatform) {
            gpuPerformance.setOnClickListener {
                val spacing = (resources.displayMetrics.density * 24).toInt()
                val dialog = MaterialAlertDialogBuilder(this)
                val content = ScrollView(dialog.context).apply {
                    setPaddingRelative(spacing, 0, spacing, spacing / 2)
                    clipToPadding = false
                    addView(GpuPerformanceControls(context, resources, showHeading = false))
                }
                dialog.setTitle(R.string.gpu_performance_heading)
                    .setView(content)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        } else {
            gpuPerformance.visibility = View.GONE
        }

        val settings = DisplaySettings.read(this)
        var refreshing = false
        val captureSwitch = findViewById<MaterialSwitch>(R.id.show_in_capture)
        captureSwitch.isChecked = settings.showInCapture
        captureSwitch.setOnCheckedChangeListener { _, visible ->
            if (!refreshing) DisplaySettings.setShowInCapture(this, visible)
        }
        val perRowLabel = findViewById<MaterialTextView>(R.id.items_per_row_value)
        val perRow = findViewById<Slider>(R.id.items_per_row)
        perRow.valueFrom = 1f
        perRow.valueTo = MonitorItem.entries.size.toFloat()
        perRow.stepSize = 1f
        perRow.value = settings.itemsPerRow.toFloat()
        perRowLabel.text = getString(R.string.monitor_items_per_row_value, settings.itemsPerRow)
        perRow.addOnChangeListener { _, value, fromUser ->
            val count = value.toInt()
            perRowLabel.text = getString(R.string.monitor_items_per_row_value, count)
            if (fromUser) DisplaySettings.setItemsPerRow(this, count)
        }

        val items = findViewById<LinearLayout>(R.id.monitor_items)
        val itemSwitches = MonitorItem.entries.associateWith { item ->
            val itemSwitch = layoutInflater.inflate(R.layout.monitor_item_switch, items, false) as MaterialSwitch
            itemSwitch.setText(item.label)
            itemSwitch.isChecked = settings.shows(item)
            itemSwitch.setOnCheckedChangeListener { _, visible ->
                if (!refreshing) DisplaySettings.setVisible(this, item, visible)
            }
            itemSwitch
        }
        fun arrangeSwitches(order: List<MonitorItem>) {
            if (order.withIndex().all { (index, item) -> items.getChildAt(index) === itemSwitches[item] }) return
            items.removeAllViews()
            for (item in order) items.addView(itemSwitches.getValue(item))
        }
        arrangeSwitches(settings.order)
        findViewById<MaterialButton>(R.id.reorder_monitor_items).setOnClickListener {
            MonitorOrderDialog.showMaterial(this, DisplaySettings.read(this).order) { order ->
                DisplaySettings.setOrder(this, order)
                arrangeSwitches(order)
            }
        }

        val mode = findViewById<MaterialTextView>(R.id.mode)
        val toggle = findViewById<MaterialSwitch>(R.id.peak_relative)
        toggle.isChecked = settings.peakRelative
        fun showMode(peakRelative: Boolean) {
            mode.setText(if (peakRelative) R.string.mode_peak_relative else R.string.mode_kernel_usage)
        }
        showMode(toggle.isChecked)
        toggle.setOnCheckedChangeListener { _, peakRelative ->
            if (!refreshing) DisplaySettings.setCpuPeakRelative(this, peakRelative)
            showMode(peakRelative)
        }
        val gpuMode = findViewById<MaterialTextView>(R.id.gpu_mode)
        val gpuToggle = findViewById<MaterialSwitch>(R.id.gpu_peak_relative)
        fun showGpuMode(peakRelative: Boolean) {
            gpuMode.setText(if (peakRelative) R.string.gpu_mode_peak_relative else R.string.gpu_mode_driver_usage)
        }
        gpuToggle.isChecked = settings.gpuPeakRelative
        showGpuMode(gpuToggle.isChecked)
        gpuToggle.setOnCheckedChangeListener { _, peakRelative ->
            if (!refreshing) DisplaySettings.setGpuPeakRelative(this, peakRelative)
            showGpuMode(peakRelative)
        }
        val guardStatus = findViewById<MaterialTextView>(R.id.crash_guard_status)
        val guardReset = findViewById<MaterialButton>(R.id.crash_guard_reset)
        fun refreshGuardStatus() {
            val status = CrashGuardStore.snapshotStatus(this)
            val blocked = status.getStringArrayList(CrashGuardStore.KEY_BLOCKED_HOSTS).orEmpty()
            if (blocked.isEmpty()) {
                guardStatus.setText(R.string.crash_guard_normal)
            } else {
                val labels = blocked.joinToString(", ") { host ->
                    when (host) {
                        GpuPerformanceSettings.SDHMS -> "SDHMS"
                        GpuPerformanceSettings.GOS -> "GOS"
                        DisplaySettings.GAME_BOOSTER -> "Game Booster"
                        else -> host
                    }
                }
                guardStatus.text = getString(R.string.crash_guard_blocked, labels)
            }
        }
        refreshGuardStatus()
        guardReset.setOnClickListener {
            guardReset.isEnabled = false
            val app = applicationContext
            Thread({
                val saved = runCatching {
                    CrashGuardStore.resetAll(app).getBoolean(CrashGuardStore.KEY_RESET_SAVED)
                }.getOrDefault(false)
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    guardReset.isEnabled = true
                    guardStatus.setText(if (saved) R.string.crash_guard_reset_done else R.string.crash_guard_reset_failed)
                }
            }, "GameMonitorGuardReset").start()
        }

        refreshSettings = {
            val latest = DisplaySettings.read(this)
            refreshing = true
            perRow.value = latest.itemsPerRow.toFloat()
            toggle.isChecked = latest.peakRelative
            gpuToggle.isChecked = latest.gpuPeakRelative
            captureSwitch.isChecked = latest.showInCapture
            arrangeSwitches(latest.order)
            for ((item, itemSwitch) in itemSwitches) itemSwitch.isChecked = latest.shows(item)
            refreshing = false
            refreshGuardStatus()
        }

        val reload = findViewById<MaterialButton>(R.id.reload_game_booster)
        val reloadStatus = findViewById<MaterialTextView>(R.id.reload_status)
        GameBoosterReload.state.observe(this) { state ->
            reload.isEnabled = state != GameBoosterReload.State.RUNNING
            reloadStatus.visibility = if (state == null) View.GONE else View.VISIBLE
            state?.let { reloadStatus.setText(it.message) }
        }
        reload.setOnClickListener {
            val primaryUser = getSystemService(UserManager::class.java)?.isSystemUser == true
            GameBoosterReload.request(primaryUser)
        }
    }
}
