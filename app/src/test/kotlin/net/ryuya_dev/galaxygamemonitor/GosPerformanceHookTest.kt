package net.ryuya_dev.galaxygamemonitor

import net.ryuya_dev.galaxygamemonitor.GosPerformanceHook.BypassConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GosPerformanceHookTest {
    @Test fun screenChangesSkipOnlyObservedIdleSessionsWithAllBypassesDisabled() {
        fun shouldSync(
            game: Boolean = false,
            bypass: BypassConfig = BypassConfig(),
            initialSyncDone: Boolean = true,
            observingConfig: Boolean = true,
        ) = GosPerformanceHook.shouldSyncOnScreenChange(game, bypass, initialSyncDone, observingConfig)

        assertFalse(shouldSync())
        assertTrue(shouldSync(game = true))
        assertTrue(shouldSync(bypass = BypassConfig(gpu = true)))
        assertTrue(shouldSync(bypass = BypassConfig(cpu = true)))
        assertTrue(shouldSync(bypass = BypassConfig(npu = true)))
        assertTrue(shouldSync(initialSyncDone = false))
        assertTrue(shouldSync(observingConfig = false))
    }

    @Test fun fullTrackerPassesNewTokensThroughButUpdatesExistingRequests() {
        val requests = mutableMapOf<Int, IntArray>()
        repeat(32) { token ->
            assertTrue(GosPerformanceHook.trackRequest(requests, token, intArrayOf(536875010, 500)))
        }
        val incoming = intArrayOf(536875010, 422)
        fun process(token: Int) = if (GosPerformanceHook.trackRequest(requests, token, incoming)) {
            GosPerformanceHook.withoutGpuMax(incoming)
        } else incoming
        assertSame(incoming, process(32))
        assertFalse(32 in requests)
        assertTrue(process(31).isEmpty())
        assertSame(incoming, requests[31])
        requests.remove(0)
        assertTrue(process(32).isEmpty())
        assertEquals(32, requests.size)
    }

    @Test fun providerFailuresStopPollingEvenDuringGameAndRecoverOnNotification() {
        val schedule = GosSyncSchedule()
        for (game in listOf(true, false)) {
            schedule.start(refresh = true)
            for (delay in listOf(2_000L, 4_000L, 8_000L, 16_000L)) {
                assertEquals(delay, schedule.nextDelayMs(game, failed = true))
                schedule.start(refresh = false)
            }
            assertNull(schedule.nextDelayMs(game, failed = true))
        }
        schedule.start(refresh = true)
        assertEquals(2_000L, schedule.nextDelayMs(game = true, failed = true))
        schedule.start(refresh = false)
        assertEquals(2_000L, schedule.nextDelayMs(game = true, failed = false))
        assertNull(schedule.nextDelayMs(game = false, failed = false))
        assertEquals(2_000L, schedule.nextDelayMs(game = false, failed = true))
    }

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
