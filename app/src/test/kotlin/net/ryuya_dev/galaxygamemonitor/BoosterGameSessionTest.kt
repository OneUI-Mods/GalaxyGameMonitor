package net.ryuya_dev.galaxygamemonitor

import net.ryuya_dev.galaxygamemonitor.GmuSessionPolling.Selection
import net.ryuya_dev.galaxygamemonitor.GpuPerformanceSettings.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoosterGameSessionTest {
    private val polling = GmuSessionPolling()
    private val reports = mutableListOf<Boolean>()
    private var mode = Selection.UNKNOWN
    private var reads = 0

    private fun sync(screenOn: Boolean = true, refresh: Boolean = false) = polling.sync(
        screenOn,
        refresh,
        read = { reads++; mode },
        active = { true },
        report = { reports.add(it); mode },
    )

    @Test fun unavailableModeRetriesThenStopsOnSystemAndRestartsOnSettingChange() {
        assertEquals(2_000L, sync())
        assertEquals(4_000L, sync())
        assertEquals(Selection.UNKNOWN, polling.selection)
        mode = Selection.SYSTEM
        assertNull(sync())
        assertEquals(Selection.SYSTEM, polling.selection)
        assertTrue(reports.isEmpty())
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync(refresh = true))
        assertEquals(Selection.CONTROLLED, polling.selection)
        assertEquals(listOf(true), reports)
        mode = Selection.SYSTEM
        assertNull(sync(refresh = true))
        assertEquals(Selection.SYSTEM, polling.selection)
    }

    @Test fun retriesStopUntilANewEventAndResumeAfterSuccess() {
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, null), List(5) { sync() })
        assertTrue(reports.isEmpty())
        assertEquals(2_000L, sync(refresh = true))
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        mode = Selection.UNKNOWN
        assertEquals(2_000L, sync())
        assertEquals(4_000L, sync())
    }

    @Test fun screenOffEndsSessionOnceAndStopsAllPollingUntilScreenOn() {
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        repeat(3) { assertNull(sync(screenOn = false, refresh = true)) }
        assertEquals(1, reads)
        assertEquals(listOf(true, false), reports)
        assertEquals(2_000L, sync(refresh = true))
        assertEquals(2, reads)
        assertEquals(listOf(true, false, true), reports)
    }

    @Test fun lostHelperCannotKeepAnActiveStatusOrEffectiveFps() {
        val previous = GmuPerformanceController.State(true, Status.ACTIVE, 120)
        val waiting = previous.withoutSession()
        assertEquals(Status.WAITING, waiting.status)
        assertTrue(waiting.game)
        assertNull(waiting.effective)
        assertEquals(Status.ROOT_REQUIRED, previous.copy(status = Status.ROOT_REQUIRED).withoutSession().status)
    }
}
