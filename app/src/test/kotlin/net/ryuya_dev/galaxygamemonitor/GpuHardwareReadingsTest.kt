package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GpuHardwareReadingsTest {
    @Test
    fun normalizesGosRequestsAndKernelCeilings() {
        assertEquals(222, GpuHardwareReadings.toMhz(222))
        assertEquals(222, GpuHardwareReadings.toMhz(222_000))
        assertEquals(1100, GpuHardwareReadings.toMhz(1_100_000_000))
        assertNull(GpuHardwareReadings.toMhz(-1))
    }

    @Test
    fun readsOnlyAnActiveFirmwareTarget() {
        val current = """
            penalty_up: 90          Status: Active
             target_fps:        60          Status: Active
          num_samples_up: 5          Status: Active
        """.trimIndent()
        assertEquals(60, GpuHardwareReadings.parseActiveGmuFps(current))
        assertNull(GpuHardwareReadings.parseActiveGmuFps(current.replace("60          Status: Active", "60          Status: Inactive")))
    }

    @get:Rule val sysfs = TemporaryFolder()

    private fun write(path: String, value: String) = File(sysfs.root, path).apply {
        parentFile?.mkdirs()
        writeText(value)
    }

    @Test fun samsungReadingsRemainAvailableWithoutKgslOrGmu() {
        val limit = write("kernel/gpu/gpu_max_clock", "846000")
        val cpu = write("devices/system/cpu/cpufreq_limit/cpufreq_max_limit", "2304000")
        val hardware = GpuHardwareReadings(sysfs.root)
        assertEquals(GpuHardwareReadings.Ceiling(846, false), hardware.ceiling())
        assertEquals(GpuHardwareReadings.CpuCeiling(2304), hardware.cpuCeiling())
        assertNull(hardware.npuCeiling())
        assertFalse(hardware.supportsGmu)
        assertNull(hardware.effectiveGmuFps())
        limit.writeText("0")
        cpu.writeText("-2")
        assertNull(hardware.ceiling())
        assertNull(hardware.cpuCeiling())
        cpu.writeText("-1")
        assertEquals(GpuHardwareReadings.CpuCeiling(0), hardware.cpuCeiling())
    }

    @Test fun requiresBothGmuNodesAndUsesOnlyTheActiveTarget() {
        val gmu = "class/kgsl/kgsl-3d0/gmu"
        write("kernel/gpu/gpu_max_clock", "850")
        write("$gmu/dcvs/aggregated_max_gpuclk", "600000000")
        val tunables = write("$gmu/dcvs/dcvs_tunables_cur", "target_fps: 60 Status: Active")
        val partial = GpuHardwareReadings(sysfs.root)
        assertFalse(partial.supportsGmu)
        assertNull(partial.effectiveGmuFps())
        write("$gmu/dcvs_tunables/target_fps", "120")
        val hardware = GpuHardwareReadings(sysfs.root)
        assertTrue(hardware.supportsGmu)
        assertEquals(GpuHardwareReadings.Ceiling(600, true), hardware.ceiling())
        assertEquals(60, hardware.effectiveGmuFps())
        tunables.writeText("target_fps: 120 Status: Inactive")
        assertNull(hardware.effectiveGmuFps())
        assertTrue(tunables.delete())
        assertFalse(GpuHardwareReadings(sysfs.root).supportsGmu)
    }

    @Test fun ignoresSavedOverridesOnDevicesWithoutGmu() {
        val override = GpuPerformanceSettings.Mode.FPS_120
        assertEquals(GpuPerformanceSettings.Mode.SYSTEM, selectedGmuMode(override.ordinal, false))
        assertEquals(GpuPerformanceSettings.Mode.SYSTEM, selectedGmuMode(Int.MAX_VALUE, true))
        assertEquals(override, selectedGmuMode(override.ordinal, true))
    }
}
