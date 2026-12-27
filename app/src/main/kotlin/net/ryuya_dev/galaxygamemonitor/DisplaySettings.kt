package net.ryuya_dev.galaxygamemonitor

import android.annotation.SuppressLint
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log

internal enum class MonitorItem(val bit: Int, val label: Int) {
    FPS(1 shl 0, R.string.monitor_fps),
    CPU(1 shl 1, R.string.monitor_cpu),
    GPU(1 shl 2, R.string.monitor_gpu),
    GPU_CLOCK(1 shl 3, R.string.monitor_gpu_clock),
    RAM(1 shl 4, R.string.monitor_ram),
    GAME_RAM(1 shl 7, R.string.monitor_game_ram),
    BATTERY_LEVEL(1 shl 6, R.string.monitor_battery_level),
    BATTERY_TEMPERATURE(1 shl 5, R.string.monitor_battery_temperature),
    BATTERY_POWER(1 shl 8, R.string.monitor_battery_power),
}

internal data class MonitorSettings(
    val peakRelative: Boolean,
    val gpuPeakRelative: Boolean,
    val visibleItems: Int,
    val itemsPerRow: Int,
    val order: List<MonitorItem>,
    val showInCapture: Boolean,
) {
    fun shows(item: MonitorItem): Boolean = visibleItems and item.bit != 0
}

internal object DisplaySettings {
    const val GAME_BOOSTER = "com.samsung.android.game.gametools"
    const val READ = "get_display_settings"
    const val UPDATE = "update_display_settings"
    const val READ_GAME_MEMORY = "read_game_memory"
    const val KEY_GAME_PIDS = "game_pids"
    const val KEY_GAME_RESIDENT_PSS = "game_resident_pss"
    const val KEY_PEAK_RELATIVE = "peak_relative"
    const val KEY_GPU_PEAK_RELATIVE = "gpu_peak_relative"
    const val KEY_VISIBLE_ITEMS = "visible_items"
    const val KEY_ITEMS_PER_ROW = "items_per_row"
    const val KEY_ITEM_ORDER = "item_order"
    const val KEY_SHOW_IN_CAPTURE = "show_in_capture"
    const val KEY_ITEM_BIT = "item_bit"
    const val KEY_ITEM_VISIBLE = "item_visible"
    const val DEFAULT_PEAK_RELATIVE = false
    const val DEFAULT_ITEMS_PER_ROW = 4
    private const val KEY_KNOWN_ITEMS = "known_items"
    private const val PREVIOUS_ITEMS = 0b111111
    val allItems = MonitorItem.entries.fold(0) { bits, item -> bits or item.bit }
    val defaults = MonitorSettings(DEFAULT_PEAK_RELATIVE, false, allItems, DEFAULT_ITEMS_PER_ROW, MonitorItem.entries, true)
    // バックグラウンドのプロセスにも変更を遅延なく通知する。
    private const val NOTIFY_NO_DELAY = 1 shl 15
    val uri: Uri = Uri.parse("content://net.ryuya_dev.galaxygamemonitor.settings/display")

    fun read(context: Context): MonitorSettings = preferences(context).let {
        val known = it.getInt(KEY_KNOWN_ITEMS, PREVIOUS_ITEMS)
        val visible = it.getInt(KEY_VISIBLE_ITEMS, allItems) or (allItems and known.inv())
        MonitorSettings(
            it.getBoolean(KEY_PEAK_RELATIVE, DEFAULT_PEAK_RELATIVE),
            it.getBoolean(KEY_GPU_PEAK_RELATIVE, false),
            visible and allItems,
            rowCount(it.getInt(KEY_ITEMS_PER_ROW, DEFAULT_ITEMS_PER_ROW)),
            parseOrder(it.getString(KEY_ITEM_ORDER, null)),
            it.getBoolean(KEY_SHOW_IN_CAPTURE, true),
        )
    }

    fun setCpuPeakRelative(context: Context, enabled: Boolean) =
        updateBoolean(context, KEY_PEAK_RELATIVE, DEFAULT_PEAK_RELATIVE, enabled)

    fun setGpuPeakRelative(context: Context, enabled: Boolean) =
        updateBoolean(context, KEY_GPU_PEAK_RELATIVE, false, enabled)

    private fun updateBoolean(context: Context, key: String, default: Boolean, enabled: Boolean) {
        val preferences = preferences(context)
        if (preferences.getBoolean(key, default) == enabled) return
        preferences.edit().putBoolean(key, enabled).apply()
        notifyChange(context)
    }

    @Synchronized
    fun setVisible(context: Context, item: MonitorItem, visible: Boolean) {
        val current = read(context).visibleItems
        val updated = if (visible) current or item.bit else current and item.bit.inv()
        if (updated == current) return
        preferences(context).edit().putInt(KEY_VISIBLE_ITEMS, updated).putInt(KEY_KNOWN_ITEMS, allItems).apply()
        notifyChange(context)
    }

    fun setItemsPerRow(context: Context, requested: Int) {
        val count = rowCount(requested)
        val preferences = preferences(context)
        if (rowCount(preferences.getInt(KEY_ITEMS_PER_ROW, DEFAULT_ITEMS_PER_ROW)) == count) return
        preferences.edit().putInt(KEY_ITEMS_PER_ROW, count).apply()
        notifyChange(context)
    }

    fun setOrder(context: Context, order: List<MonitorItem>) {
        require(order.size == MonitorItem.entries.size && order.distinct().size == order.size)
        if (read(context).order == order) return
        preferences(context).edit().putString(KEY_ITEM_ORDER, serializeOrder(order)).apply()
        notifyChange(context)
    }

    fun setShowInCapture(context: Context, visible: Boolean) =
        updateBoolean(context, KEY_SHOW_IN_CAPTURE, true, visible)

    fun serializeOrder(order: List<MonitorItem>): String = order.joinToString(",") { it.bit.toString() }

    private fun parseOrder(value: String?): List<MonitorItem> {
        if (value.isNullOrEmpty()) return MonitorItem.entries
        val saved = value.split(',').mapNotNull { token ->
            val bit = token.toIntOrNull()
            MonitorItem.entries.firstOrNull { it.bit == bit }
        }
        return (saved + MonitorItem.entries).distinct()
    }

    // 設定アプリ更新中に Provider が終了しても、呼び出し元は次回の同期で再接続できるようにする。
    fun callRemote(resolver: ContentResolver, method: String, extras: Bundle? = null): Bundle? =
        try {
            resolver.acquireUnstableContentProviderClient(uri)?.use { it.call(method, null, extras) }
        } catch (_: RemoteException) {
            null
        }

    fun readRemote(context: Context): MonitorSettings? =
        callRemote(context.contentResolver, READ)?.let(::fromBundle)

    fun updateRemote(context: Context, changes: Bundle) {
        checkNotNull(callRemote(context.contentResolver, UPDATE, changes))
    }

    fun readGameMemory(context: Context, pids: IntArray): Long? {
        val args = Bundle().apply { putIntArray(KEY_GAME_PIDS, pids) }
        return callRemote(context.contentResolver, READ_GAME_MEMORY, args)
            ?.getLong(KEY_GAME_RESIDENT_PSS)?.takeIf { it > 0L }
    }

    fun fromBundle(bundle: Bundle) = MonitorSettings(
        bundle.getBoolean(KEY_PEAK_RELATIVE, DEFAULT_PEAK_RELATIVE),
        bundle.getBoolean(KEY_GPU_PEAK_RELATIVE, false),
        bundle.getInt(KEY_VISIBLE_ITEMS, allItems) and allItems,
        rowCount(bundle.getInt(KEY_ITEMS_PER_ROW, DEFAULT_ITEMS_PER_ROW)),
        parseOrder(bundle.getString(KEY_ITEM_ORDER)),
        bundle.getBoolean(KEY_SHOW_IN_CAPTURE, true),
    )

    private fun rowCount(count: Int) = count.coerceIn(1, MonitorItem.entries.size)

    @SuppressLint("WrongConstant")
    private fun notifyChange(context: Context) {
        context.contentResolver.notifyChange(uri, null, ContentResolver.NOTIFY_UPDATE or NOTIFY_NO_DELAY)
    }

    private fun preferences(context: Context) =
        DirectBootStorage.sharedPreferences(context, "display_settings")
}

class DisplaySettingsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val caller = callingPackage
        val owner = requireNotNull(context)
        val ownApp = Binder.getCallingUid() == owner.applicationInfo.uid
        when (method) {
            GpuPerformanceSettings.READ -> {
                if (!ownApp && caller != DisplaySettings.GAME_BOOSTER && caller != GpuPerformanceSettings.GOS) throw SecurityException()
                return GpuPerformanceSettings.snapshot(owner)
            }
            GpuPerformanceSettings.UPDATE -> {
                if (!ownApp && caller != DisplaySettings.GAME_BOOSTER) throw SecurityException()
                GpuPerformanceSettings.update(owner, requireNotNull(extras))
                return GpuPerformanceSettings.snapshot(owner)
            }
            GpuPerformanceSettings.SDHMS_CONFIG -> {
                if (caller != GpuPerformanceSettings.SDHMS) throw SecurityException()
                return GpuPerformanceSettings.sdhmsConfig(owner)
            }
            GpuPerformanceSettings.SDHMS_SESSION -> {
                if (caller != GpuPerformanceSettings.SDHMS) throw SecurityException()
                GpuPerformanceSettings.reportSdhms(owner, Binder.getCallingPid(), requireNotNull(extras))
                return Bundle.EMPTY
            }
            GpuPerformanceSettings.SDHMS_REFRESH -> {
                if (!ownApp && caller != DisplaySettings.GAME_BOOSTER) throw SecurityException()
                GpuPerformanceSettings.refreshSdhms(owner)
                return GpuPerformanceSettings.snapshot(owner)
            }
            GpuPerformanceSettings.GOS_SESSION -> {
                if (caller != GpuPerformanceSettings.GOS) throw SecurityException()
                GpuPerformanceSettings.reportGos(owner, requireNotNull(extras))
                return GpuPerformanceSettings.gosConfig(owner)
            }
            GpuPerformanceSettings.BOOSTER_SESSION -> {
                if (caller != DisplaySettings.GAME_BOOSTER) throw SecurityException()
                if (!GpuPerformanceSettings.supportedOnPlatform) return Bundle.EMPTY
                val config = GpuPerformanceSettings.read(owner)
                val heartbeat = GmuPerformanceController.report(
                    owner,
                    config.mode.fps != null && extras?.getBoolean(GpuPerformanceSettings.KEY_GAME) == true,
                    config.mode.fps,
                )
                return Bundle().apply {
                    putInt(GpuPerformanceSettings.KEY_MODE, config.mode.ordinal)
                    if (heartbeat != null) putBinder(GpuPerformanceSettings.KEY_BOOSTER_HEARTBEAT, heartbeat)
                }
            }
            DexFeatureCache.METHOD_READ -> {
                if (!ownApp && caller != DisplaySettings.GAME_BOOSTER && caller != GpuPerformanceSettings.GOS && caller != GpuPerformanceSettings.SDHMS) {
                    throw SecurityException()
                }
                val key = requireNotNull(extras?.getString(DexFeatureCache.KEY_CACHE_KEY))
                return DexFeatureCache.readFromStore(owner, key)
            }
            DexFeatureCache.METHOD_READ_BATCH -> {
                if (!ownApp && caller != DisplaySettings.GAME_BOOSTER && caller != GpuPerformanceSettings.GOS && caller != GpuPerformanceSettings.SDHMS) {
                    throw SecurityException()
                }
                val keys = extras?.getStringArrayList(DexFeatureCache.KEY_CACHE_KEYS).orEmpty()
                return DexFeatureCache.readBatchFromStore(owner, keys)
            }
            DexFeatureCache.METHOD_WRITE -> {
                if (!ownApp && caller != DisplaySettings.GAME_BOOSTER && caller != GpuPerformanceSettings.GOS && caller != GpuPerformanceSettings.SDHMS) {
                    throw SecurityException()
                }
                val args = requireNotNull(extras)
                val key = requireNotNull(args.getString(DexFeatureCache.KEY_CACHE_KEY))
                val state = requireNotNull(args.getString(DexFeatureCache.KEY_STATE))
                val keys = args.getStringArrayList(DexFeatureCache.KEY_KEYS).orEmpty()
                val values = args.getStringArrayList(DexFeatureCache.KEY_VALUES).orEmpty()
                DexFeatureCache.writeToStore(owner, key, state, keys, values)
                return Bundle.EMPTY
            }
            CrashGuardStore.METHOD_SYNC -> {
                if (caller != DisplaySettings.GAME_BOOSTER && caller != GpuPerformanceSettings.GOS && caller != GpuPerformanceSettings.SDHMS) {
                    throw SecurityException()
                }
                val args = requireNotNull(extras)
                val blocked = args.getBoolean(CrashGuardStore.KEY_BLOCKED, false)
                val crashCount = args.getInt(CrashGuardStore.KEY_CRASH_COUNT, 0)
                val reason = args.getString(CrashGuardStore.KEY_REASON).orEmpty()
                val epoch = args.getLong(CrashGuardStore.KEY_RESET_EPOCH, 0L)
                return CrashGuardStore.recordHostReport(owner, caller, blocked, crashCount, reason, epoch)
            }
            CrashGuardStore.METHOD_STATUS -> {
                if (!ownApp && caller != DisplaySettings.GAME_BOOSTER && caller != GpuPerformanceSettings.GOS && caller != GpuPerformanceSettings.SDHMS) {
                    throw SecurityException()
                }
                return CrashGuardStore.snapshotStatus(owner)
            }
            CrashGuardStore.METHOD_RESET -> {
                if (!ownApp) throw SecurityException()
                return CrashGuardStore.resetAll(owner)
            }
        }
        if (caller != DisplaySettings.GAME_BOOSTER) {
            throw SecurityException("Only Game Booster can access the monitor settings")
        }
        when (method) {
            DisplaySettings.READ -> Unit
            DisplaySettings.UPDATE -> update(owner, requireNotNull(extras))
            DisplaySettings.READ_GAME_MEMORY -> {
                val pids = requireNotNull(extras?.getIntArray(DisplaySettings.KEY_GAME_PIDS))
                if (pids.isEmpty()) return Bundle.EMPTY
                val sample = if (pids.size <= DetailedGameMemory.MAX_PROCESSES) {
                    DetailedGameMemory.readKiB(pids)
                } else {
                    var total = 0L
                    for (group in pids.distinct().chunked(DetailedGameMemory.MAX_PROCESSES)) {
                        total += DetailedGameMemory.readKiB(group.toIntArray()) ?: return Bundle.EMPTY
                    }
                    total
                }
                return if (sample == null) Bundle.EMPTY else Bundle().apply {
                    putLong(DisplaySettings.KEY_GAME_RESIDENT_PSS, sample)
                }
            }
            else -> throw IllegalArgumentException("Unknown monitor settings method")
        }
        val settings = DisplaySettings.read(owner)
        return Bundle().apply {
            putBoolean(DisplaySettings.KEY_PEAK_RELATIVE, settings.peakRelative)
            putBoolean(DisplaySettings.KEY_GPU_PEAK_RELATIVE, settings.gpuPeakRelative)
            putInt(DisplaySettings.KEY_VISIBLE_ITEMS, settings.visibleItems)
            putInt(DisplaySettings.KEY_ITEMS_PER_ROW, settings.itemsPerRow)
            putString(DisplaySettings.KEY_ITEM_ORDER, DisplaySettings.serializeOrder(settings.order))
            putBoolean(DisplaySettings.KEY_SHOW_IN_CAPTURE, settings.showInCapture)
        }
    }

    private fun update(owner: Context, changes: Bundle) {
        when {
            changes.containsKey(DisplaySettings.KEY_ITEM_BIT) -> {
                val item = MonitorItem.entries.singleOrNull { it.bit == changes.getInt(DisplaySettings.KEY_ITEM_BIT) }
                require(item != null && changes.containsKey(DisplaySettings.KEY_ITEM_VISIBLE))
                DisplaySettings.setVisible(owner, item, changes.getBoolean(DisplaySettings.KEY_ITEM_VISIBLE))
            }
            changes.containsKey(DisplaySettings.KEY_ITEMS_PER_ROW) ->
                DisplaySettings.setItemsPerRow(owner, changes.getInt(DisplaySettings.KEY_ITEMS_PER_ROW))
            changes.containsKey(DisplaySettings.KEY_ITEM_ORDER) -> {
                val requested = requireNotNull(changes.getString(DisplaySettings.KEY_ITEM_ORDER))
                val order = DisplaySettings.fromBundle(changes).order
                require(DisplaySettings.serializeOrder(order) == requested)
                DisplaySettings.setOrder(owner, order)
            }
            changes.containsKey(DisplaySettings.KEY_PEAK_RELATIVE) ->
                DisplaySettings.setCpuPeakRelative(owner, changes.getBoolean(DisplaySettings.KEY_PEAK_RELATIVE))
            changes.containsKey(DisplaySettings.KEY_GPU_PEAK_RELATIVE) ->
                DisplaySettings.setGpuPeakRelative(owner, changes.getBoolean(DisplaySettings.KEY_GPU_PEAK_RELATIVE))
            changes.containsKey(DisplaySettings.KEY_SHOW_IN_CAPTURE) ->
                DisplaySettings.setShowInCapture(owner, changes.getBoolean(DisplaySettings.KEY_SHOW_IN_CAPTURE))
            else -> throw IllegalArgumentException("Missing monitor setting")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}

internal class GameBoosterDisplaySettings(
    context: Context,
    private val onUsageChanged: () -> Unit,
) {
    private val resolver = context.contentResolver
    private var observing = false
    @Volatile private var closed = false
    @Volatile private var cached: MonitorSettings? = null
    private var lastKnown = DisplaySettings.defaults
    private var lastReported: Boolean? = null
    private var retryAfterMs = 0L
    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            invalidate()
        }
    }

    @Synchronized
    private fun invalidate() {
        if (closed) return
        retryAfterMs = 0L
        cached = null
    }

    fun settings(): MonitorSettings = cached ?: readSetting()

    @Synchronized
    fun close() {
        closed = true
        if (observing) {
            observing = false
            runCatching { resolver.unregisterContentObserver(observer) }
        }
    }

    @Synchronized
    private fun readSetting(): MonitorSettings {
        if (closed) return DisplaySettings.defaults
        cached?.let { return it }
        val now = SystemClock.elapsedRealtime()
        if (now < retryAfterMs) return lastKnown

        val current = try {
            if (!observing) {
                resolver.registerContentObserver(DisplaySettings.uri, false, observer)
                observing = true
            }
            DisplaySettings.callRemote(resolver, DisplaySettings.READ)?.let(DisplaySettings::fromBundle)
        } catch (error: RuntimeException) {
            Log.w("GalaxyGameMonitor", "Display settings unavailable: ${error.javaClass.simpleName}")
            null
        }
        if (current == null) {
            retryAfterMs = now + 10_000
            return lastKnown
        }

        if (lastKnown.peakRelative != current.peakRelative || lastKnown.gpuPeakRelative != current.gpuPeakRelative ||
            lastKnown.shows(MonitorItem.CPU) != current.shows(MonitorItem.CPU) ||
            lastKnown.shows(MonitorItem.GPU) != current.shows(MonitorItem.GPU)
        ) onUsageChanged()
        lastKnown = current
        cached = current
        if (lastReported != current.peakRelative) {
            lastReported = current.peakRelative
            Log.i("GalaxyGameMonitor", if (current.peakRelative) "CPU mode: peak-relative" else "CPU mode: busy time")
        }
        return current
    }
}
