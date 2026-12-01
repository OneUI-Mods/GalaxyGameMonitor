package dev.ryuya.galaxygamemonitor

import android.content.res.Configuration
import android.os.Build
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
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val lightBackground = nightMode != Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBackground
            isAppearanceLightNavigationBars = lightBackground
        }
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.settings_screen)) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }

        if (Build.VERSION.SDK_INT == 35) {
            findViewById<MaterialTextView>(R.id.module_setup).setText(R.string.module_setup_legacy_panel)
        }
        val gpuPerformance = findViewById<MaterialButton>(R.id.gpu_performance_button)
        if (GpuPerformanceSettings.supportedOnPlatform) {
            gpuPerformance.setOnClickListener {
                val spacing = (resources.displayMetrics.density * 24).toInt()
                val content = ScrollView(this).apply {
                    setPaddingRelative(spacing, 0, spacing, 0)
                    addView(GpuPerformanceControls(this@MainActivity, resources, showHeading = false))
                }
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.gpu_performance_heading)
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
