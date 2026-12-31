package net.ryuya_dev.galaxygamemonitor

import java.io.File

internal class GpuHardwareReadings(sysfs: File) {
    private val gmu = File(sysfs, "$KGSL/gmu")
    private val aggregate = File(gmu, "dcvs/aggregated_max_gpuclk")
    private val samsungLimit = File(sysfs, "kernel/gpu/gpu_max_clock")
    private val tunables = File(gmu, "dcvs/dcvs_tunables_cur")
    private val target = File(gmu, "dcvs_tunables/target_fps")
    private val cpuMaxLimit = File(sysfs, "devices/system/cpu/cpufreq_limit/cpufreq_max_limit")
    private val npuCurState = File(sysfs, "class/npu_state/cur_state")

    // 設定値と実効値の両方がある場合だけ GMU を使う。書き込み権限はヘルパーで再確認する。
    val supportsGmu by lazy {
        try {
            target.isFile && tunables.isFile
        } catch (_: SecurityException) {
            false
        }
    }

    data class Ceiling(val mhz: Int, val aggregated: Boolean)

    /** CPU 共有上限の読み取り結果（null は読み取り不可、mhz == 0 は上限なし）。 */
    data class CpuCeiling(val mhz: Int)

    /** NPU 状態上限の読み取り結果（state == 0 は制限なし、1 以上はスロットリング段数）。 */
    data class NpuCeiling(val state: Int)

    fun ceiling(): Ceiling? = readClock(aggregate)?.let { Ceiling(it, true) }
        ?: readClock(samsungLimit)?.let { Ceiling(it, false) }

    /** Samsung cpufreq_limit の現在の CPU 共有上限（-1 は無制限として 0 を返す）を取得する。 */
    fun cpuCeiling(): CpuCeiling? {
        val raw = cpuMaxLimit.readKernelText()?.trim()?.toLongOrNull() ?: return null
        if (raw == -1L || raw == 0L) return CpuCeiling(0)
        return toMhz(raw)?.let(::CpuCeiling)
    }

    /** NPU の現在の制限状態（0 は無制限、正の値は制限レベル）を取得する。 */
    fun npuCeiling(): NpuCeiling? {
        val raw = npuCurState.readKernelText()?.trim()?.toIntOrNull() ?: return null
        return raw.takeIf { it >= 0 }?.let(::NpuCeiling)
    }

    fun effectiveGmuFps(): Int? =
        if (supportsGmu) tunables.readKernelText()?.let(::parseActiveGmuFps) else null

    private fun readClock(file: File): Int? = file.readKernelText()?.trim()?.toLongOrNull()?.let(::toMhz)

    companion object {
        const val KGSL = "class/kgsl/kgsl-3d0"
        val device by lazy { GpuHardwareReadings(File("/sys")) }
        private val activeFps = Regex("(?m)^\\s*target_fps:[ \\t]*(\\d+)[ \\t]+Status:[ \\t]+Active[ \\t]*$")

        internal fun parseActiveGmuFps(reading: String): Int? =
            activeFps.find(reading)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

        fun toMhz(value: Long): Int? = when (value) {
            in 1..9_999 -> value.toInt()
            in 10_000..9_999_999 -> (value / 1_000).toInt()
            in 10_000_000..9_999_999_999 -> (value / 1_000_000).toInt()
            else -> null
        }
    }
}
