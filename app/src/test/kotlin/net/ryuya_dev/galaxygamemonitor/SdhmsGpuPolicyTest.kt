package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SdhmsGpuPolicyTest {
    @Test fun enablesOnGosBypassTransition() {
        assertTrue(SdhmsGpuPolicy.afterUpdate(false, false, true, null))
    }

    @Test fun preservesManualOverrideUntilNextTransition() {
        assertFalse(SdhmsGpuPolicy.afterUpdate(true, true, true, false))
        assertFalse(SdhmsGpuPolicy.afterUpdate(true, false, true, null))
        assertTrue(SdhmsGpuPolicy.afterUpdate(true, false, true, true))
    }

    @Test fun restoresStockSdhmsGamePolicyWhenGosControlsTheCeiling() {
        assertFalse(SdhmsGpuPolicy.afterUpdate(true, true, false, null))
        assertFalse(SdhmsGpuPolicy.afterUpdate(false, false, false, true))
        assertFalse(SdhmsGpuPolicy.afterUpdate(true, true, false, true))
    }

    @Test fun removesOnlyVerifiedGameReleasesPerDomain() {
        assertTrue(SdhmsGpuPolicy.isGameRelease("SPA", "GPUFreqMax", true, intArrayOf(-1)))
        assertTrue(SdhmsGpuPolicy.isGameRelease("GameSDK", "GPUFreqMax", true, intArrayOf(-1)))
        assertFalse(SdhmsGpuPolicy.isGameRelease("Camera", "GPUFreqMax", true, intArrayOf(-1)))
        assertFalse(SdhmsGpuPolicy.isGameRelease("SPA", "CPUFreqMax", true, intArrayOf(-1)))
        assertFalse(SdhmsGpuPolicy.isGameRelease("SPA", "GPUFreqMax", false, intArrayOf(-1)))
        assertFalse(SdhmsGpuPolicy.isGameRelease("GameSDK", "GPUFreqMax", true, intArrayOf(-1, 578)))

        assertTrue(SdhmsGpuPolicy.isGameRelease(ThermalDomain.CPU, "SPA", "CPUFreqMax", true, intArrayOf(-1)))
        assertTrue(SdhmsGpuPolicy.isGameRelease(ThermalDomain.CPU, "GameSDK", "CPUFreqMax", true, intArrayOf(-1)))
        assertFalse(SdhmsGpuPolicy.isGameRelease(ThermalDomain.CPU, "SPA", "CPUFreqMax", true, intArrayOf(0)))

        assertTrue(SdhmsGpuPolicy.isGameRelease(ThermalDomain.NPU, "SPA", "NPUStateMax", true, intArrayOf(-1)))
        assertTrue(SdhmsGpuPolicy.isGameRelease(ThermalDomain.NPU, "GameSDK", "NPUStateMax", true, intArrayOf(0)))
        assertFalse(SdhmsGpuPolicy.isGameRelease(ThermalDomain.NPU, "SPA", "NPUStateMax", true, intArrayOf(1)))
    }
}
