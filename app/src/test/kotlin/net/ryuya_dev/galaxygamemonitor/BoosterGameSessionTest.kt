package net.ryuya_dev.galaxygamemonitor

import net.ryuya_dev.galaxygamemonitor.GmuSessionPolling.Selection
import net.ryuya_dev.galaxygamemonitor.GpuPerformanceSettings.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoosterGameSessionTest {
    private val polling = GmuSessionPolling()
    private val reports = mutableListOf<Boolean>()
    private var mode = Selection.UNKNOWN
    private var gameActive = true
    private var reads = 0
    private var activeChecks = 0

    private fun sync(screenOn: Boolean = true, refresh: Boolean = false) = polling.sync(
        screenOn,
        refresh,
        read = { reads++; mode },
        active = { activeChecks++; gameActive },
        report = { reports.add(it); mode },
    )

    @Test fun idlePollsEveryFiveSecondsAndReportsOnlyOnce() {
        mode = Selection.CONTROLLED
        gameActive = false
        repeat(4) { assertEquals(5_000L, sync()) }
        assertEquals(4, activeChecks)
        assertEquals(1, reads)
        assertEquals(listOf(false), reports)
    }

    @Test fun gameTransitionsImmediatelyChangeReportsAndPollingInterval() {
        mode = Selection.CONTROLLED
        gameActive = false
        assertEquals(5_000L, sync())
        gameActive = true
        assertEquals(2_000L, sync())
        assertEquals(listOf(false, true), reports)
        repeat(6) { assertEquals(2_000L, sync()) }
        assertEquals(listOf(false, true), reports)
        gameActive = false
        assertEquals(5_000L, sync())
        assertEquals(listOf(false, true, false), reports)
        assertEquals(1, reads)
        assertNull(sync(screenOn = false, refresh = true))
        assertEquals(listOf(false, true, false), reports)
    }

    @Test fun refreshReadsModeAndReportsEvenWhenGameStateIsUnchanged() {
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        assertEquals(2_000L, sync(refresh = true))
        assertEquals(2, reads)
        assertEquals(listOf(true, true), reports)
    }

    @Test fun idleRefreshToSystemStopsWithoutCheckingOrReportingAgain() {
        mode = Selection.CONTROLLED
        gameActive = false
        assertEquals(5_000L, sync())
        mode = Selection.SYSTEM
        assertNull(sync(refresh = true))
        assertEquals(Selection.SYSTEM, polling.selection)
        assertEquals(2, reads)
        assertEquals(1, activeChecks)
        assertEquals(listOf(false), reports)
    }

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
        assertEquals(5, reads)
        assertEquals(1, activeChecks)
        assertEquals(listOf(true, false), reports)
        assertNull(sync(screenOn = false, refresh = true))
        assertEquals(listOf(true, false), reports)
    }

    @Test fun retriesStopUntilANewEventAndResumeAfterSuccess() {
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, null), List(5) { sync() })
        assertTrue(reports.isEmpty())
        assertEquals(2_000L, sync(refresh = true))
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        mode = Selection.UNKNOWN
        gameActive = false
        assertEquals(2_000L, sync())
        assertEquals(4_000L, sync())
        mode = Selection.CONTROLLED
        assertEquals(5_000L, sync())
        assertEquals(listOf(true, false, false), reports)
    }

    @Test fun failedRefreshForcesAnotherReportWhenModeRecovers() {
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        mode = Selection.UNKNOWN
        assertEquals(2_000L, sync(refresh = true))
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        assertEquals(listOf(true, true), reports)
    }

    @Test fun failedRefreshPreservesPendingEndUntilScreenOff() {
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        mode = Selection.UNKNOWN
        assertEquals(2_000L, sync(refresh = true))
        repeat(2) { assertNull(sync(screenOn = false, refresh = true)) }
        assertEquals(listOf(true, false), reports)
    }

    @Test fun systemReplyToReportStopsWithoutAnotherEndReport() {
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        mode = Selection.SYSTEM
        gameActive = false
        assertNull(sync())
        assertEquals(Selection.SYSTEM, polling.selection)
        assertEquals(1, reads)
        assertNull(sync(screenOn = false, refresh = true))
        assertEquals(listOf(true, false), reports)
    }

    @Test fun screenOffWhileIdleSkipsEndAndScreenOnReportsAgain() {
        mode = Selection.CONTROLLED
        gameActive = false
        assertEquals(5_000L, sync())
        repeat(2) { assertNull(sync(screenOn = false, refresh = true)) }
        assertEquals(Selection.UNKNOWN, polling.selection)
        assertEquals(1, reads)
        assertEquals(1, activeChecks)
        assertEquals(listOf(false), reports)
        assertEquals(5_000L, sync(refresh = true))
        assertEquals(listOf(false, false), reports)
    }

    @Test fun observedSystemModeSurvivesScreenCyclesWithoutReadingOrReporting() {
        mode = Selection.SYSTEM
        assertNull(sync(refresh = true))
        assertNull(sync(screenOn = false, refresh = true))
        assertEquals(Selection.SYSTEM, polling.selection)
        for (screenOn in listOf(true, false, true)) {
            if (polling.shouldSyncOnScreenChange(observing = true)) {
                sync(screenOn, refresh = true)
            }
            assertEquals(Selection.SYSTEM, polling.selection)
        }
        assertEquals(1, reads)
        assertEquals(0, activeChecks)
        assertTrue(reports.isEmpty())
        assertTrue(polling.shouldSyncOnScreenChange(observing = false))
    }

    @Test fun settingChangeWhileScreenIsOffResumesControlOnScreenOn() {
        mode = Selection.SYSTEM
        assertNull(sync(refresh = true))
        mode = Selection.CONTROLLED
        polling.invalidateSystemSelection()
        assertNull(sync(screenOn = false, refresh = true))
        assertEquals(1, reads)
        assertTrue(polling.shouldSyncOnScreenChange(observing = true))
        assertEquals(2_000L, sync(refresh = true))
        assertEquals(Selection.CONTROLLED, polling.selection)
        assertEquals(2, reads)
        assertEquals(listOf(true), reports)
    }

    @Test fun screenOffEndsSessionOnceAndStopsAllPollingUntilScreenOn() {
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        repeat(3) { assertNull(sync(screenOn = false, refresh = true)) }
        assertEquals(Selection.UNKNOWN, polling.selection)
        assertEquals(1, reads)
        assertEquals(1, activeChecks)
        assertEquals(listOf(true, false), reports)
        assertEquals(2_000L, sync(refresh = true))
        assertEquals(2, reads)
        assertEquals(listOf(true, false, true), reports)
    }

    @Test fun heartbeatRunsEveryFourSecondsWithoutRepeatingProviderReports() {
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        var elapsedMs = 0L
        val sentAt = mutableListOf<Long>()
        val heartbeat = GmuSessionHeartbeat(elapsedMs) { sentAt.add(it) }
        repeat(6) {
            elapsedMs += checkNotNull(sync())
            heartbeat.tick(elapsedMs)
        }
        assertFalse(heartbeat.failed)
        assertEquals(listOf(4_000L, 8_000L, 12_000L), sentAt)
        assertEquals(listOf(true), reports)
        assertEquals(1, reads)
    }

    @Test fun failedHeartbeatRequestsASingleReconnectOnTheNextPoll() {
        mode = Selection.CONTROLLED
        assertEquals(2_000L, sync())
        var attempts = 0
        val heartbeat = GmuSessionHeartbeat(0L) { attempts++; false }
        heartbeat.tick(4_000L)
        assertTrue(heartbeat.failed)
        assertEquals(2_000L, sync(refresh = heartbeat.failed))
        assertEquals(2, reads)
        assertEquals(listOf(true, true), reports)
        heartbeat.tick(8_000L)
        assertEquals(1, attempts)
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
