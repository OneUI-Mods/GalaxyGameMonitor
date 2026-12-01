package dev.ryuya.galaxygamemonitor

import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.text.NumberFormat
import kotlin.math.roundToInt

/** The One UI 7 panel supplies the refresh cadence. This popup adds no polling. */
internal class LegacyPanelMonitor(private val capture: MonitorCapture) {
    private val main = Handler(Looper.getMainLooper())
    private var panel: Panel? = null
    @Volatile private var popup: LivePopup? = null
    @Volatile private var closed = false
    private val updates = Any()
    private var pending: Pair<LivePopup, Reading>? = null
    private val render = Runnable {
        val (owner, reading) = synchronized(updates) { pending.also { pending = null } } ?: return@Runnable
        if (popup === owner && !closed) {
            runCatching {
                capture.update(owner.content, reading.settings.showInCapture)
                owner.update(reading)
            }.onFailure { dismiss(owner) }
        }
    }

    val visible: Boolean get() = popup != null && !closed

    fun attachExisting() = onMain {
        if (closed) return@onMain
        WindowInspector.getGlobalWindowViews().firstOrNull {
            (it.layoutParams as? WindowManager.LayoutParams)?.title?.contentEquals(WINDOW_TITLE) == true
        }?.let(::onWindowAdded)
    }

    fun onWindowAdded(root: View) = onMain {
        if (closed || panel?.footer?.isAttachedToWindow == true) return@onMain
        val footer = (root.findViewById<View>(root.idOf("cl_main_menu_bottom_monitor")) as? ViewGroup)
            ?: return@onMain
        val fps = footer.findViewById<TextView>(root.idOf("tv_bottom_title_fps")) ?: return@onMain
        val ram = footer.findViewById<TextView>(root.idOf("tv_bottom_value_memory")) ?: return@onMain
        val background = footer.parent as? ViewGroup ?: return@onMain
        val fpsGroup = fps.parent as? ViewGroup ?: return@onMain
        val ramGroup = ram.parent as? ViewGroup ?: return@onMain
        if (background.id != root.idOf("cl_bg") || fpsGroup.id != root.idOf("cl_bottom_fps") ||
            ramGroup.id != root.idOf("cl_bottom_memory") || fpsGroup.parent !== footer ||
            ramGroup.parent !== footer || footer.hasOnClickListeners()
        ) return@onMain
        panel?.detach()
        panel = Panel(footer, ram)
    }

    fun sample(read: () -> Reading) {
        val owner = popup ?: return
        if (closed) return
        val reading = read()
        synchronized(updates) {
            if (closed || popup !== owner) return
            val scheduled = pending != null
            pending = owner to reading
            if (!scheduled && !main.post(render)) pending = null
        }
    }

    fun close() {
        closed = true
        synchronized(updates) {
            pending = null
            main.removeCallbacks(render)
        }
        onMain { panel?.detach() }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }

    private fun View.idOf(name: String): Int = resources.getIdentifier(name, "id", context.packageName)

    private inner class Panel(val footer: ViewGroup, private val ram: TextView) : View.OnAttachStateChangeListener {
        private val clickable = footer.isClickable
        private val focusable = footer.focusable
        private val visibility = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            if (!footer.isShown) popup?.let(::dismiss)
        }
        private var observing = false

        init {
            footer.setOnClickListener { toggle() }
            footer.addOnAttachStateChangeListener(this)
            if (footer.isAttachedToWindow) onViewAttachedToWindow(footer)
        }

        private fun toggle() {
            if (closed || !footer.isAttachedToWindow || !footer.isShown) return
            popup?.let { dismiss(it); return }
            runCatching {
                val strings = footer.context.createPackageContext(BuildConfig.APPLICATION_ID, 0).resources
                val next = LivePopup(footer, ram, strings)
                next.window.setOnDismissListener { clearPopup(next) }
                next.window.showAsDropDown(footer, 0, -footer.height, Gravity.END)
                if (next.window.isShowing) {
                    popup = next
                    capture.onWindowAdded(next.content)
                }
            }.onFailure {
                popup?.let(::dismiss)
                Log.w(TAG, "Could not show the game panel monitor", it)
            }
        }

        override fun onViewAttachedToWindow(v: View) {
            if (observing) return
            footer.viewTreeObserver.addOnGlobalLayoutListener(visibility)
            observing = true
        }

        override fun onViewDetachedFromWindow(v: View) = detach()

        fun detach() {
            if (panel !== this) return
            panel = null
            popup?.let(::dismiss)
            if (observing && footer.viewTreeObserver.isAlive) {
                footer.viewTreeObserver.removeOnGlobalLayoutListener(visibility)
            }
            footer.removeOnAttachStateChangeListener(this)
            footer.setOnClickListener(null)
            footer.isClickable = clickable
            footer.focusable = focusable
        }
    }

    private fun dismiss(owner: LivePopup) {
        clearPopup(owner)
        owner.window.dismiss()
    }

    private fun clearPopup(owner: LivePopup) {
        if (popup === owner) popup = null
    }

    private class LivePopup(footer: View, private val ram: TextView, strings: Resources) {
        private val context = footer.context
        private val labels = mapOf(
            MonitorItem.FPS to "FPS", MonitorItem.CPU to "CPU %", MonitorItem.GPU to "GPU %",
            MonitorItem.GPU_CLOCK to "MHz", MonitorItem.RAM to "RAM",
            MonitorItem.GAME_RAM to "GAME GiB", MonitorItem.BATTERY_LEVEL to "BAT %",
            MonitorItem.BATTERY_TEMPERATURE to "BAT °C", MonitorItem.BATTERY_POWER to "BAT W",
        )
        private val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(12))
        }
        private val title = TextView(context).apply {
            text = strings.getText(R.string.monitor_in_game_action)
            setTextAppearance(android.R.style.TextAppearance_Material_Title)
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(12), dp(12), dp(4))
        }
        val content = ScrollView(context).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(grid)
            })
        }
        private val popupWidth = (footer.resources.displayMetrics.widthPixels - dp(24)).coerceIn(dp(120), dp(400))
        val window = PopupWindow(content, popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
            isOutsideTouchable = true
            elevation = dp(8).toFloat()
            setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xff22252b.toInt())
            })
        }
        private val cells = mutableMapOf<MonitorItem, TextView>()
        private var items: List<MonitorItem>? = null
        private var rowSize = 0
        private val number = NumberFormat.getNumberInstance(footer.resources.configuration.locales[0]).apply {
            maximumFractionDigits = 1
            isGroupingUsed = false
        }

        fun update(reading: Reading) {
            val requested = reading.settings.order.filter(reading.settings::shows)
            val perRow = minOf(reading.settings.itemsPerRow, (popupWidth / dp(68)).coerceAtLeast(1))
            if (items != requested || rowSize != perRow) {
                rebuild(requested, perRow)
                items = requested
                rowSize = perRow
            }
            for ((item, text) in cells) {
                val value = when (item) {
                    MonitorItem.FPS -> reading.fps?.let(number::format)
                    MonitorItem.CPU -> reading.cpu?.let(number::format)
                    MonitorItem.GPU -> reading.gpu?.let(number::format)
                    MonitorItem.GPU_CLOCK -> reading.clock?.let(number::format)
                    MonitorItem.RAM -> ram.text.takeIf(CharSequence::isNotBlank)
                    MonitorItem.GAME_RAM -> reading.gameRamKiB?.let { number.format(it / 1_048_576.0) }
                    MonitorItem.BATTERY_LEVEL -> reading.battery?.percent?.let(number::format)
                    MonitorItem.BATTERY_TEMPERATURE -> reading.battery?.temperatureTenthsC?.let { number.format(it / 10.0) }
                    MonitorItem.BATTERY_POWER -> reading.battery?.dischargeTenthsW?.let { number.format(it / 10.0) }
                }
                val display = value ?: "—"
                if (!text.text.contentEquals(display)) text.text = display
            }
        }

        private fun rebuild(items: List<MonitorItem>, perRow: Int) {
            cells.clear()
            grid.removeAllViews()
            for (row in items.chunked(perRow)) {
                val line = LinearLayout(context)
                for (item in row) {
                    val column = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(dp(2), dp(6), dp(2), dp(2))
                    }
                    val name = TextView(context).apply {
                        text = labels.getValue(item)
                        setTextColor(0xffc5c9d1.toInt())
                        textSize = 11f
                    }
                    val value = TextView(context).apply {
                        setTextColor(Color.WHITE)
                        setSingleLine()
                        textSize = 16f
                    }
                    column.addView(name)
                    column.addView(value)
                    line.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    cells[item] = value
                }
                grid.addView(line)
            }
        }

        private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    }

    data class Reading(
        val settings: MonitorSettings,
        val fps: Double?,
        val cpu: Double?,
        val gpu: Double?,
        val clock: Int?,
        val battery: DeviceCapacity.BatterySample?,
        val gameRamKiB: Long?,
    )

    companion object {
        private const val TAG = "GalaxyGameMonitor"
        const val WINDOW_TITLE = "HoneyPlay GameBooster Main Panel"
    }
}

internal object LegacyMonitorTelemetry {
    private val metrics = setOf("temp_pst", "fps", "memory", "temp_lrpst")

    fun matches(request: JSONObject): Boolean {
        val start = request.optLong("start")
        val params = request.optJSONArray("params") ?: return false
        if (request.optInt("session") != -1 || start >= 0 || start == Long.MIN_VALUE ||
            request.optLong("end", -1L) != 0L || params.length() != metrics.size
        ) return false
        val names = HashSet<String>(params.length())
        for (index in 0 until params.length()) {
            val entry = params.optJSONObject(index) ?: return false
            val name = entry.optString("param")
            if (name !in metrics || !names.add(name) || entry.optInt("agg_mode", -1) != 0 ||
                entry.optLong("rate") != -start
            ) return false
        }
        return true
    }

    fun fps(reply: String): Double? {
        val samples = runCatching { JSONObject(reply).optJSONArray("fps") }.getOrNull() ?: return null
        if (samples.length() == 0) return null
        var total = 0.0
        for (index in 0 until samples.length()) {
            val sample = samples.optDouble(index)
            if (!sample.isFinite() || sample < 0) return null
            total += sample
        }
        return (total / samples.length()).takeIf(Double::isFinite)
    }
}
