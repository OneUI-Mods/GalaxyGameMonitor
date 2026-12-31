package net.ryuya_dev.galaxygamemonitor

import android.content.Context
import android.content.res.Resources
import android.database.ContentObserver
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.radiobutton.MaterialRadioButton
import net.ryuya_dev.galaxygamemonitor.GpuPerformanceSettings.Mode
import net.ryuya_dev.galaxygamemonitor.GpuPerformanceSettings.Status
import net.ryuya_dev.galaxygamemonitor.SdhmsGpuOrphanCleanup.Status as CleanupStatus

/** GPU・CPU・NPU の GOS 上限バイパス・SDHMS 温度制御・GMU 目標 FPS の設定 UI。 */
internal class GpuPerformanceControls(
    context: Context,
    private val strings: Resources,
    showHeading: Boolean = true,
    private val inGamePanel: Boolean = false,
) : LinearLayout(context) {
    // GPU 上限コントロール
    private val bypassGpu = toggle(R.string.gos_gpu_max_bypass)
    private val gosGpuStatus = detail()
    private val sdhmsGpu = toggle(R.string.sdhms_gpu_thermal)
    private val sdhmsStatus = detail()
    private val sdhmsCleanupStatus = detail().apply { visibility = View.GONE }
    private val gosGpuCeiling = detail()
    private val sdhmsGpuCeiling = detail()
    private val actualGpuCeiling = detail()

    // CPU 上限コントロール
    private val bypassCpu = toggle(R.string.gos_cpu_max_bypass)
    private val gosCpuStatus = detail()
    private val sdhmsCpu = toggle(R.string.sdhms_cpu_thermal)
    private val gosCpuCeiling = detail()
    private val sdhmsCpuCeiling = detail()
    private val actualCpuCeiling = detail()

    // NPU 上限コントロール
    private val bypassNpu = toggle(R.string.gos_npu_max_bypass)
    private val gosNpuStatus = detail()
    private val sdhmsNpu = toggle(R.string.sdhms_npu_thermal)
    private val gosNpuCeiling = detail()
    private val sdhmsNpuCeiling = detail()
    private val actualNpuCeiling = detail()

    // GMU 目標 FPS コントロール
    private val hardware = GpuHardwareReadings.device
    private val gmuSection = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
    }
    private val gmuCurrent = detail()
    private val modes = RadioGroup(context).apply { orientation = VERTICAL }
    private val gmuStatus = detail()

    private var rendering = false
    private var observing = false
    private var workerThread: HandlerThread? = null
    private var reportedGmuFps: Int? = null
    private var hardwareGmuFps: Int? = null
    private val modeButtons = Mode.entries.associateWith { mode ->
        val button = if (inGamePanel) RadioButton(context) else MaterialRadioButton(context)
        button.apply {
            id = View.generateViewId()
            text = strings.getString(mode.label)
            minHeight = dp(48)
            modes.addView(this, RadioGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private var refreshPending = false
    private val refreshView = Runnable {
        refreshPending = false
        if (observing) refresh()
    }
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            if (observing && !refreshPending) refreshPending = main.post(refreshView)
        }
    }

    init {
        orientation = VERTICAL
        if (showHeading) addHeading(R.string.gpu_performance_heading)

        // GPU セクション
        addHeading(R.string.gpu_clock_limits_heading)
        addView(bypassGpu)
        addView(gosGpuStatus)
        addView(sdhmsGpu)
        addView(sdhmsStatus)
        addView(sdhmsCleanupStatus)
        addView(gosGpuCeiling)
        addView(sdhmsGpuCeiling)
        addView(actualGpuCeiling)

        // CPU セクション
        addHeading(R.string.cpu_clock_limits_heading)
        addView(bypassCpu)
        addView(gosCpuStatus)
        addView(sdhmsCpu)
        addView(gosCpuCeiling)
        addView(sdhmsCpuCeiling)
        addView(actualCpuCeiling)

        // NPU セクション
        addHeading(R.string.npu_state_limits_heading)
        addView(bypassNpu)
        addView(gosNpuStatus)
        addView(sdhmsNpu)
        addView(gosNpuCeiling)
        addView(sdhmsNpuCeiling)
        addView(actualNpuCeiling)

        // GMU のない端末でも Samsung 共通の上限表示と操作は残す。
        gmuSection.addHeading(R.string.gmu_target)
        gmuSection.addView(gmuCurrent)
        gmuSection.addView(modes)
        gmuSection.addView(gmuStatus)
        addView(gmuSection)

        bypassGpu.setOnCheckedChangeListener { _, checked ->
            if (!rendering) update(Bundle().apply { putBoolean(GpuPerformanceSettings.KEY_BYPASS, checked) })
        }
        sdhmsGpu.setOnCheckedChangeListener { _, checked ->
            if (!rendering) update(Bundle().apply { putBoolean(GpuPerformanceSettings.KEY_SDHMS, checked) })
        }
        bypassCpu.setOnCheckedChangeListener { _, checked ->
            if (!rendering) update(Bundle().apply { putBoolean(GpuPerformanceSettings.KEY_BYPASS_CPU, checked) })
        }
        sdhmsCpu.setOnCheckedChangeListener { _, checked ->
            if (!rendering) update(Bundle().apply { putBoolean(GpuPerformanceSettings.KEY_SDHMS_CPU, checked) })
        }
        bypassNpu.setOnCheckedChangeListener { _, checked ->
            if (!rendering) update(Bundle().apply { putBoolean(GpuPerformanceSettings.KEY_BYPASS_NPU, checked) })
        }
        sdhmsNpu.setOnCheckedChangeListener { _, checked ->
            if (!rendering) update(Bundle().apply { putBoolean(GpuPerformanceSettings.KEY_SDHMS_NPU, checked) })
        }
        modes.setOnCheckedChangeListener { _, id ->
            val mode = modeButtons.entries.singleOrNull { it.value.id == id }?.key
            if (!rendering && mode != null) update(Bundle().apply { putInt(GpuPerformanceSettings.KEY_MODE, mode.ordinal) })
        }
    }

    private fun toggle(label: Int): CompoundButton {
        val switch = if (inGamePanel) Switch(context) else MaterialSwitch(context)
        return switch.apply {
            text = strings.getString(label)
            minHeight = dp(48)
        }
    }

    private fun detail() = TextView(context).apply {
        textSize = 14f
        setPaddingRelative(0, dp(3), 0, dp(3))
    }

    private fun LinearLayout.addHeading(label: Int) {
        addView(TextView(context).apply {
            text = strings.getString(label)
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isAccessibilityHeading = true
            val accent = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.colorAccent, accent, true) &&
                accent.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT
            ) setTextColor(accent.data)
            setPaddingRelative(0, dp(16), 0, dp(4))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observing = runCatching {
            context.contentResolver.registerContentObserver(GpuPerformanceSettings.uri, true, observer)
        }.isSuccess
        refresh(refreshSdhms = GpuPerformanceSettings.supportedOnPlatform)
        startReadings()
    }

    override fun onDetachedFromWindow() {
        try {
            if (observing) runCatching { context.contentResolver.unregisterContentObserver(observer) }
                .onFailure { Log.w("GalaxyGameMonitor", "Could not unregister performance observer", it) }
        } finally {
            observing = false
            main.removeCallbacks(refreshView)
            refreshPending = false
            val worker = workerThread
            workerThread = null
            runCatching { worker?.quitSafely() }
                .onFailure { Log.w("GalaxyGameMonitor", "Could not stop readings", it) }
            super.onDetachedFromWindow()
        }
    }

    private fun startReadings() {
        val thread = HandlerThread("GameMonitorGpuSettings", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        workerThread = thread
        val worker = Handler(thread.looper)
        var lastGpu: GpuHardwareReadings.Ceiling? = null
        var lastCpu: GpuHardwareReadings.CpuCeiling? = null
        var lastNpu: GpuHardwareReadings.NpuCeiling? = null
        var lastGmuSample: Long? = null
        var lastGmuFps: Int? = null
        var first = true
        val sample = object : Runnable {
            override fun run() {
                val gpu = hardware.ceiling()
                val cpu = hardware.cpuCeiling()
                val npu = hardware.npuCeiling()
                val now = SystemClock.elapsedRealtime()
                val readGmu = hardware.supportsGmu && lastGmuSample?.let { now - it >= 12_000L } != false
                val gmuFps = if (readGmu) hardware.effectiveGmuFps() else null
                val gpuChanged = first || lastGpu != gpu
                val cpuChanged = first || lastCpu != cpu
                val npuChanged = first || lastNpu != npu
                val gmuChanged = readGmu && (first || lastGmuFps != gmuFps)
                if (readGmu) {
                    lastGmuSample = now
                    lastGmuFps = gmuFps
                }
                lastGpu = gpu
                lastCpu = cpu
                lastNpu = npu
                first = false
                if (gpuChanged || cpuChanged || npuChanged || gmuChanged) {
                    post {
                        if (workerThread !== thread) return@post
                        if (gpuChanged) actualGpuCeiling.text = when {
                            gpu == null -> strings.getString(R.string.gpu_ceiling_unavailable)
                            gpu.aggregated -> strings.getString(R.string.gpu_ceiling_actual, gpu.mhz)
                            else -> strings.getString(R.string.gpu_ceiling_shared, gpu.mhz)
                        }
                        if (cpuChanged) actualCpuCeiling.text = when {
                            cpu == null -> strings.getString(R.string.cpu_ceiling_unavailable)
                            cpu.mhz <= 0 -> strings.getString(R.string.cpu_ceiling_unlimited)
                            else -> strings.getString(R.string.cpu_ceiling_shared, cpu.mhz)
                        }
                        if (npuChanged) actualNpuCeiling.text = when {
                            npu == null -> strings.getString(R.string.npu_ceiling_unavailable)
                            npu.state == 0 -> strings.getString(R.string.npu_ceiling_unlimited)
                            else -> strings.getString(R.string.npu_ceiling_actual, npu.state)
                        }
                        if (gmuChanged) {
                            hardwareGmuFps = gmuFps
                            renderGmuCurrent()
                        }
                    }
                }
                worker.postDelayed(this, 2_000L)
            }
        }
        worker.post(sample)
    }

    private fun renderGmuCurrent() {
        val fps = reportedGmuFps ?: hardwareGmuFps
        gmuCurrent.text = if (fps == null) strings.getString(R.string.gmu_current_unavailable)
            else strings.getString(R.string.gmu_effective, fps)
    }

    private fun refresh(refreshSdhms: Boolean = false) =
        render(runCatching { GpuPerformanceSettings.readRemote(context, refreshSdhms) }.getOrNull())

    private fun update(changes: Bundle) =
        render(runCatching { GpuPerformanceSettings.updateRemote(context, changes) }.getOrNull())

    private fun render(state: Bundle?) {
        rendering = true
        val available = state != null
        val sdhmsSupported = SdhmsGpuThermalHook.supportsDevice()
        bypassGpu.isEnabled = available
        bypassCpu.isEnabled = available
        bypassNpu.isEnabled = available

        val bypassGpuEnabled = state?.getBoolean(GpuPerformanceSettings.KEY_BYPASS) == true
        val bypassCpuEnabled = state?.getBoolean(GpuPerformanceSettings.KEY_BYPASS_CPU) == true
        val bypassNpuEnabled = state?.getBoolean(GpuPerformanceSettings.KEY_BYPASS_NPU) == true
        val sdhmsConnected = state?.getBoolean(GpuPerformanceSettings.KEY_SDHMS_CONNECTED) == true

        sdhmsGpu.isEnabled = bypassGpuEnabled && sdhmsSupported
        sdhmsCpu.isEnabled = bypassCpuEnabled && sdhmsSupported
        sdhmsNpu.isEnabled = bypassNpuEnabled && sdhmsSupported

        val sdhmsGpuReq = state?.getInt(GpuPerformanceSettings.KEY_SDHMS_MAX_MHZ, GpuPerformanceSettings.SDHMS_UNKNOWN)
        sdhmsGpuCeiling.text = formatSdhmsMhz(sdhmsConnected, sdhmsGpuReq, R.string.sdhms_ceiling_requested, R.string.sdhms_ceiling_no_request, R.string.sdhms_ceiling_unavailable)

        val sdhmsCpuReq = state?.getInt(GpuPerformanceSettings.KEY_SDHMS_CPU_MAX_MHZ, GpuPerformanceSettings.SDHMS_UNKNOWN)
        sdhmsCpuCeiling.text = formatSdhmsMhz(sdhmsConnected, sdhmsCpuReq, R.string.sdhms_cpu_ceiling_requested, R.string.sdhms_cpu_ceiling_no_request, R.string.sdhms_cpu_ceiling_unavailable)

        val sdhmsNpuReq = state?.getInt(GpuPerformanceSettings.KEY_SDHMS_NPU_MAX_STATE, GpuPerformanceSettings.SDHMS_UNKNOWN)
        sdhmsNpuCeiling.text = when {
            sdhmsConnected && sdhmsNpuReq != null && sdhmsNpuReq > 0 ->
                strings.getString(R.string.sdhms_npu_ceiling_requested, sdhmsNpuReq)
            sdhmsConnected && sdhmsNpuReq == GpuPerformanceSettings.SDHMS_NO_REQUEST ->
                strings.getString(R.string.sdhms_npu_ceiling_no_request)
            else -> strings.getString(R.string.sdhms_npu_ceiling_unavailable)
        }

        val cleanup = state?.getInt(GpuPerformanceSettings.KEY_SDHMS_CLEANUP, -1)
            ?.let(CleanupStatus.entries::getOrNull)
        val cleanupLabel = when (cleanup) {
            CleanupStatus.CLEARED -> R.string.sdhms_cleanup_cleared
            CleanupStatus.ROOT_REQUIRED -> R.string.sdhms_cleanup_root_required
            CleanupStatus.FAILED -> R.string.sdhms_cleanup_failed
            else -> null
        }
        sdhmsCleanupStatus.text = cleanupLabel?.let(strings::getString).orEmpty()
        sdhmsCleanupStatus.visibility = if (cleanupLabel == null) View.GONE else View.VISIBLE

        // 書き込みを担当するアプリ側の判定に合わせる。
        val gmuSupported = state?.getBoolean(GpuPerformanceSettings.KEY_GMU_SUPPORTED) == true
        gmuSection.visibility = if (gmuSupported) View.VISIBLE else View.GONE
        modeButtons.values.forEach { it.isEnabled = gmuSupported }
        if (state == null) {
            gosGpuStatus.text = strings.getString(R.string.monitor_settings_unavailable)
            gosCpuStatus.text = ""
            gosNpuStatus.text = ""
            sdhmsStatus.text = ""
            gosGpuCeiling.text = strings.getString(R.string.gos_ceiling_unavailable)
            gosCpuCeiling.text = strings.getString(R.string.gos_cpu_ceiling_unavailable)
            gosNpuCeiling.text = strings.getString(R.string.gos_npu_ceiling_unavailable)
            gmuStatus.text = ""
            reportedGmuFps = null
        } else {
            val game = inGamePanel || state.getBoolean(GpuPerformanceSettings.KEY_GAME)
            val connected = state.getBoolean(GpuPerformanceSettings.KEY_GOS_CONNECTED)
            val gosBlocked = state.getBoolean(GpuPerformanceSettings.KEY_GOS_BLOCKED)
            val sdhmsBlocked = state.getBoolean(GpuPerformanceSettings.KEY_SDHMS_BLOCKED)

            val gosGpuReq = state.getInt(GpuPerformanceSettings.KEY_GOS_MAX_MHZ)
            gosGpuCeiling.text = formatGosMhz(connected, gosGpuReq, R.string.gos_ceiling_requested, R.string.gos_ceiling_no_request, R.string.gos_ceiling_unavailable)

            val gosCpuReq = state.getInt(GpuPerformanceSettings.KEY_GOS_CPU_MAX_MHZ)
            gosCpuCeiling.text = formatGosMhz(connected, gosCpuReq, R.string.gos_cpu_ceiling_requested, R.string.gos_cpu_ceiling_no_request, R.string.gos_cpu_ceiling_unavailable)

            val gosNpuReq = state.getInt(GpuPerformanceSettings.KEY_GOS_NPU_MAX_STATE)
            gosNpuCeiling.text = when {
                gosNpuReq > 0 -> strings.getString(R.string.gos_npu_ceiling_requested, gosNpuReq)
                connected -> strings.getString(R.string.gos_npu_ceiling_no_request)
                else -> strings.getString(R.string.gos_npu_ceiling_unavailable)
            }

            bypassGpu.isChecked = bypassGpuEnabled
            sdhmsGpu.isChecked = state.getBoolean(GpuPerformanceSettings.KEY_SDHMS)
            bypassCpu.isChecked = bypassCpuEnabled
            sdhmsCpu.isChecked = state.getBoolean(GpuPerformanceSettings.KEY_SDHMS_CPU)
            bypassNpu.isChecked = bypassNpuEnabled
            sdhmsNpu.isChecked = state.getBoolean(GpuPerformanceSettings.KEY_SDHMS_NPU)

            val anySdhmsChecked = sdhmsGpu.isChecked || sdhmsCpu.isChecked || sdhmsNpu.isChecked
            sdhmsStatus.text = when {
                !sdhmsSupported -> strings.getString(R.string.sdhms_gpu_unsupported)
                anySdhmsChecked && sdhmsBlocked && !sdhmsConnected -> strings.getString(R.string.sdhms_gpu_blocked)
                anySdhmsChecked && !sdhmsConnected -> strings.getString(R.string.sdhms_gpu_disconnected)
                else -> ""
            }

            gosGpuStatus.text = formatGosStatus(
                bypassGpuEnabled, connected, gosBlocked, state.getBoolean(GpuPerformanceSettings.KEY_MATCHED),
                game, R.string.gos_gpu_max_waiting,
            )
            gosCpuStatus.text = formatGosStatus(
                bypassCpuEnabled, connected, gosBlocked, state.getBoolean(GpuPerformanceSettings.KEY_MATCHED_CPU),
                game, R.string.gos_cpu_max_waiting,
            )
            gosNpuStatus.text = formatGosStatus(
                bypassNpuEnabled, connected, gosBlocked, state.getBoolean(GpuPerformanceSettings.KEY_MATCHED_NPU),
                game, R.string.gos_npu_max_waiting,
            )

            val mode = Mode.entries.getOrElse(state.getInt(GpuPerformanceSettings.KEY_MODE)) { Mode.SYSTEM }
            modes.check(modeButtons.getValue(mode).id)
            val status = Status.entries.getOrElse(state.getInt(GpuPerformanceSettings.KEY_STATUS)) { Status.IDLE }
            reportedGmuFps = state.getInt(GpuPerformanceSettings.KEY_EFFECTIVE).takeIf { it > 0 }
            gmuStatus.text = when (status) {
                Status.ACTIVE -> ""
                Status.WAITING -> strings.getString(R.string.gmu_waiting)
                Status.BUSY -> strings.getString(R.string.gmu_busy)
                Status.ROOT_REQUIRED -> strings.getString(R.string.gmu_root_required)
                Status.UNSUPPORTED -> strings.getString(R.string.gmu_unsupported)
                Status.FAILED -> strings.getString(R.string.gmu_failed)
                Status.IDLE -> when {
                    mode == Mode.SYSTEM -> ""
                    game -> strings.getString(R.string.gmu_waiting)
                    else -> strings.getString(R.string.gmu_waiting_for_game)
                }
            }
        }
        for (status in listOf(gosGpuStatus, gosCpuStatus, gosNpuStatus, sdhmsStatus, gmuStatus)) {
            status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        }
        renderGmuCurrent()
        rendering = false
    }

    private fun formatSdhmsMhz(
        connected: Boolean,
        requested: Int?,
        requestedRes: Int,
        noRequestRes: Int,
        unavailableRes: Int,
    ): String = when {
        connected && requested != null && requested > 0 -> strings.getString(requestedRes, requested)
        connected && requested == GpuPerformanceSettings.SDHMS_NO_REQUEST -> strings.getString(noRequestRes)
        else -> strings.getString(unavailableRes)
    }

    private fun formatGosMhz(
        connected: Boolean,
        requested: Int,
        requestedRes: Int,
        noRequestRes: Int,
        unavailableRes: Int,
    ): String = when {
        requested > 0 -> strings.getString(requestedRes, requested)
        connected -> strings.getString(noRequestRes)
        else -> strings.getString(unavailableRes)
    }

    private fun formatGosStatus(
        bypassEnabled: Boolean,
        connected: Boolean,
        blocked: Boolean,
        matched: Boolean,
        game: Boolean,
        waitingRes: Int,
    ): String {
        val label = when {
            !bypassEnabled -> null
            blocked && !connected -> R.string.gos_gpu_max_blocked
            !connected -> R.string.gos_gpu_max_disconnected
            matched -> null
            game -> waitingRes
            else -> R.string.gpu_waiting_for_game
        }
        return label?.let(strings::getString).orEmpty()
    }
}
