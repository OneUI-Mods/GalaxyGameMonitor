package net.ryuya_dev.galaxygamemonitor

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.HardwarePropertiesManager
import android.os.SystemClock
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt

internal class DeviceCapacity(private val context: Context) {
    data class CpuSample(val percentage: Double, val source: String, val peakRelative: Boolean)
    data class BatterySample(
        val temperatureTenthsC: Int?,
        val percent: Int?,
        val dischargeTenthsW: Int?,
    )

    private data class Counters(
        val timeMs: Long,
        val fromHardwareManager: Boolean,
        val cpu: Map<Int, CpuTime>,
        val clocks: List<List<ClockTime>>,
    )

    // ポリシーを取得できない端末では、稼働時間の比率だけを使う。
    private val policies by lazy { CpuPolicy.discover(File("/sys/devices/system/cpu")) }
    private val gpu = GpuUsage()
    private val batteryTempFile = File("/sys/class/power_supply/battery/temp")
    private val canReadBatteryTemp by lazy(batteryTempFile::canRead)
    private val batteryCapacityFile = File("/sys/class/power_supply/battery/capacity")
    private val canReadBatteryCapacity by lazy(batteryCapacityFile::canRead)
    private val batteryVoltageAvgFile = File("/sys/class/power_supply/battery/voltage_avg")
    private val batteryVoltageNowFile = File("/sys/class/power_supply/battery/voltage_now")
    private var canReadBatteryVoltageAvg = batteryVoltageAvgFile.canRead()
    private var canReadBatteryVoltageNow = batteryVoltageNowFile.canRead()
    private val batteryManager by lazy { context.getSystemService(BatteryManager::class.java) }
    private val procStat = File("/proc/stat")
    private val canReadProcStat by lazy(procStat::canRead)
    private val hardwareManager by lazy { context.getSystemService(HardwarePropertiesManager::class.java) }
    private var previous: Counters? = null
    private var retryHardwareManagerAfterMs = 0L
    private var nextBatteryReadingMs = 0L
    private var sampledBatteryPower = false
    private var lastBattery = BatterySample(null, null, null)

    @Synchronized
    fun resetUsageSamples() {
        previous = null
        gpu.resetSample()
    }

    @Synchronized
    fun cpuUsage(peakRelative: Boolean): CpuSample? {
        val now = SystemClock.elapsedRealtime()
        val before = previous
        if (before != null && now - before.timeMs < MIN_SAMPLE_MS) return null

        val kernelTimes = if (canReadProcStat) procTimes() else null
        val times = kernelTimes ?: hardwareTimes(now) ?: return null
        val fromHardwareManager = kernelTimes == null
        val clockTimes = if (peakRelative) policies.map(::clockTimes) else emptyList()
        previous = Counters(now, fromHardwareManager, times, clockTimes)
        if (before == null || now - before.timeMs > MAX_SAMPLE_MS ||
            before.fromHardwareManager != fromHardwareManager
        ) return null

        val source = if (fromHardwareManager) "Android hardware service" else "/proc/stat"
        if (peakRelative) {
            peakCpuUsage(before, times, clockTimes)?.let { return CpuSample(it, source, true) }
        }
        return CpuTime.usage(before.cpu, times)?.let { CpuSample(it, source, false) }
    }

    private fun peakCpuUsage(
        before: Counters,
        times: Map<Int, CpuTime>,
        clockTimes: List<List<ClockTime>>,
    ): Double? {
        val fractions = policies.mapIndexed { index, policy ->
            PeakLoad.averageClock(before.clocks.getOrElse(index) { emptyList() }, clockTimes[index], policy.peakKHz)
                ?: currentClockFraction(policy)
                ?: return null
        }
        return PeakLoad.cpu(policies, before.cpu, times, fractions)
    }

    fun gpuReading(includeUsage: Boolean, peakRelative: Boolean, includeClock: Boolean): GpuUsage.Reading =
        gpu.sample(includeUsage, peakRelative, includeClock)

    @Synchronized
    fun battery(includePower: Boolean): BatterySample {
        val now = SystemClock.elapsedRealtime()
        if (now < nextBatteryReadingMs && sampledBatteryPower == includePower) return lastBattery
        nextBatteryReadingMs = now + BATTERY_SAMPLE_MS
        sampledBatteryPower = includePower
        val temperature = if (canReadBatteryTemp) number(batteryTempFile)
            ?.takeIf { it in -400..1000 }?.toInt() else null
        val percent = if (canReadBatteryCapacity) number(batteryCapacityFile)
            ?.takeIf { it in 0..100 }?.toInt() else null
        val current = if (includePower) readBatteryCurrent() else null
        val sysfsVoltageMv = current?.let {
            readVoltageMv(it.averaged) ?: readVoltageMv(!it.averaged)
        }
        val broadcast = if (temperature == null || percent == null ||
            (includePower && current != null && sysfsVoltageMv == null)
        ) batteryBroadcast() else null
        val reportedTemperature = broadcast
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it in -400..1000 }
        val reportedPercent = broadcast?.let {
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
            if (scale > 0 && level in 0..scale) ((100L * level + scale / 2) / scale).toInt() else null
        }
        val voltageMv = sysfsVoltageMv ?: broadcast?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)?.takeIf { it > 0 }
        val discharge = if (voltageMv != null && current != null) {
            batteryDischargeTenthsW(voltageMv, current.microAmps)
        } else null
        lastBattery = BatterySample(temperature ?: reportedTemperature, percent ?: reportedPercent, discharge)
        return lastBattery
    }

    private fun readBatteryCurrent(): BatteryCurrentReading? {
        val averageUa = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
        }.getOrNull()
        val nowUa = if (averageUa == null || averageUa == Int.MIN_VALUE || averageUa == 0) {
            runCatching {
                batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            }.getOrNull()
        } else null
        return selectBatteryCurrentUa(averageUa, nowUa)
    }

    private fun readVoltageMv(averaged: Boolean): Int? {
        val file = if (averaged) {
            if (!canReadBatteryVoltageAvg) return null
            batteryVoltageAvgFile
        } else {
            if (!canReadBatteryVoltageNow) return null
            batteryVoltageNowFile
        }
        val text = file.readKernelText()
        if (text == null) {
            if (averaged) canReadBatteryVoltageAvg = false else canReadBatteryVoltageNow = false
            return null
        }
        return text.trim().toLongOrNull()?.let(::normalizeBatteryVoltageMv)
    }

    private fun batteryBroadcast(): Intent? = runCatching {
        context.registerReceiver(null, BATTERY_CHANGED, Context.RECEIVER_NOT_EXPORTED)
    }.getOrNull()?.takeIf { it.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) }

    private fun hardwareTimes(now: Long): Map<Int, CpuTime>? {
        if (now < retryHardwareManagerAfterMs) return null
        val times = try {
            hardwareManager?.cpuUsages?.mapIndexedNotNull { index, value ->
                value?.let { index to CpuTime(it.active, it.total) }
            }?.toMap()?.takeIf { it.values.any { sample -> sample.total > 0 } }
        } catch (_: RuntimeException) {
            null
        }
        if (times == null) retryHardwareManagerAfterMs = now + 10_000
        return times
    }

    private fun procTimes(): Map<Int, CpuTime>? = try {
        procStat.useLines { lines ->
            val cores = mutableMapOf<Int, CpuTime>()
            for (line in lines) {
                if (!line.startsWith("cpu")) break
                val (core, time) = parseProcStatLine(line) ?: continue
                cores[core] = time
            }
            cores.takeIf { it.isNotEmpty() }
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun clockTimes(policy: CpuPolicy): List<ClockTime> = try {
        policy.timeInState.useLines { lines ->
            buildList {
                for (line in lines) {
                    add(parseClockTimeLine(line) ?: continue)
                }
            }
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }

    private fun currentClockFraction(policy: CpuPolicy): Double? =
        number(policy.currentFrequency)?.takeIf { it > 0 }
            ?.let { (it.toDouble() / policy.peakKHz).coerceAtMost(1.0) }

    private fun number(file: File): Long? = read(file)?.toLongOrNull()

    private fun read(file: File): String? = file.readKernelText()?.trim()

    companion object {
        private const val MIN_SAMPLE_MS = 150
        private const val MAX_SAMPLE_MS = 4_000
        private const val BATTERY_SAMPLE_MS = 3_000L
        private val BATTERY_CHANGED = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    }
}

// 従来と同じ区切り文字を使い、各フィールドは元の行の範囲を指定して数値に変換する。
private fun Char.isFieldSeparator(): Boolean =
    this == ' ' || this == '\t' || this == '\n' || this == '\r' || this == '\u000C'

private fun String.fieldStart(offset: Int): Int {
    var index = offset
    while (index < length && this[index].isFieldSeparator()) index++
    return index
}

private fun String.fieldEnd(offset: Int): Int {
    var index = offset
    while (index < length && !this[index].isFieldSeparator()) index++
    return index
}

internal fun parseProcStatLine(line: String): Pair<Int, CpuTime>? {
    if (line.length < 4 || !line.startsWith("cpu") || line[3] !in '0'..'9') return null
    return try {
        var end = line.fieldEnd(3)
        val core = Integer.parseInt(line, 3, end, 10)
        var total = 0L
        var idle = 0L
        // ゲストの時間は user と nice に含まれるため、先頭の 8 項目だけを加算する。
        for (index in 0 until 8) {
            val start = line.fieldStart(end)
            if (start == line.length) return null
            end = line.fieldEnd(start)
            val ticks = java.lang.Long.parseLong(line, start, end, 10)
            total += ticks
            if (index == 3 || index == 4) idle += ticks
        }
        core to CpuTime(total - idle, total)
    } catch (_: NumberFormatException) {
        null
    }
}

internal fun parseClockTimeLine(line: String): ClockTime? {
    val frequencyStart = line.fieldStart(0)
    val frequencyEnd = line.fieldEnd(frequencyStart)
    val ticksStart = line.fieldStart(frequencyEnd)
    if (ticksStart == line.length) return null
    return try {
        val frequency = java.lang.Long.parseLong(line, frequencyStart, frequencyEnd, 10)
        val ticks = java.lang.Long.parseLong(line, ticksStart, line.fieldEnd(ticksStart), 10)
        ClockTime(frequency, ticks)
    } catch (_: NumberFormatException) {
        null
    }
}

internal data class BatteryCurrentReading(val microAmps: Int, val averaged: Boolean)

internal fun selectBatteryCurrentUa(averageUa: Int?, nowUa: Int?): BatteryCurrentReading? {
    val validNowUa = nowUa?.takeUnless { it == Int.MIN_VALUE }
    if (averageUa != null && averageUa != Int.MIN_VALUE) {
        // バイパス充電時のゼロは維持し、瞬時電流が 100 mA 以上なら平均値のゼロ固定とみなす。
        if (averageUa == 0 && validNowUa != null && abs(validNowUa.toLong()) >= 100_000L) {
            return BatteryCurrentReading(validNowUa, averaged = false)
        }
        return BatteryCurrentReading(averageUa, averaged = true)
    }
    return validNowUa?.let { BatteryCurrentReading(it, averaged = false) }
}

internal fun normalizeBatteryVoltageMv(raw: Long): Int? = when (raw) {
    in 2_000L..20_000L -> raw.toInt()
    in 2_000_000L..20_000_000L -> ((raw + 500L) / 1_000L).toInt()
    else -> null
}

internal fun batteryDischargeTenthsW(voltageMv: Int, currentUa: Int): Int? {
    if (voltageMv <= 0 || currentUa == Int.MIN_VALUE) return null
    // Android は充電方向を正とするため、放電方向が正になるように変換する。
    return (-currentUa.toDouble() * voltageMv / 100_000_000.0).roundToInt()
}
