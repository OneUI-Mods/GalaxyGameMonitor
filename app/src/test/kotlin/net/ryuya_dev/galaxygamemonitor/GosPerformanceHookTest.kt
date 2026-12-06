package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Test

class GosPerformanceHookTest {
    @Test fun stripsEveryGpuCeilingAndPreservesOtherPairs() {
        val gpuMax = 536875010
        val request = intArrayOf(gpuMax, 500, 123, 2_112_000, gpuMax, 422, 456, -1)
        assertArrayEquals(intArrayOf(123, 2_112_000, 456, -1), GosPerformanceHook.withoutGpuMax(request))
        assertArrayEquals(intArrayOf(), GosPerformanceHook.withoutGpuMax(intArrayOf(gpuMax, 500)))
    }

    @Test fun filtersCpuAndNpuCeilingsIndependently() {
        val gpuMax = 536875010
        val cpuMax = 301993986
        val cpuPrimeMax = 285216774
        val npuMax = 1342181378
        val request = intArrayOf(gpuMax, 500, cpuMax, 1_747_200, cpuPrimeMax, 2_400_000, npuMax, 2, 999, 1)

        assertArrayEquals(
            intArrayOf(gpuMax, 500, npuMax, 2, 999, 1),
            GosPerformanceHook.filterResources(request, suppressGpu = false, suppressCpu = true, suppressNpu = false),
        )
        assertArrayEquals(
            intArrayOf(gpuMax, 500, cpuMax, 1_747_200, cpuPrimeMax, 2_400_000, 999, 1),
            GosPerformanceHook.filterResources(request, suppressGpu = false, suppressCpu = false, suppressNpu = true),
        )
        assertArrayEquals(
            intArrayOf(999, 1),
            GosPerformanceHook.filterResources(request, suppressGpu = true, suppressCpu = true, suppressNpu = true),
        )
    }

    @Test fun reusesTheUnchangedArray() {
        val request = intArrayOf(123, 2_112_000, 456, -1)
        assertSame(request, GosPerformanceHook.withoutGpuMax(request))
        assertSame(request, GosPerformanceHook.filterResources(request, suppressGpu = false, suppressCpu = false, suppressNpu = false))
    }
}
