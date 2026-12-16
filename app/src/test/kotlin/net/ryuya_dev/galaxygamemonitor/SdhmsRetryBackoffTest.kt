package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SdhmsRetryBackoffTest {
    private val backoff = SdhmsRetryBackoff()

    @Test fun doublesDelayAndStopsAfterFourRetries() {
        for (delay in listOf(2_000L, 4_000L, 8_000L, 16_000L)) {
            assertEquals(delay, backoff.nextDelayMs())
            backoff.onRetryStarted()
        }
        assertNull(backoff.nextDelayMs())
        assertNull(backoff.nextDelayMs())
    }

    @Test fun repeatedFailuresWhilePendingDoNotConsumeAttempts() {
        assertEquals(2_000L, backoff.nextDelayMs())
        repeat(5) { assertNull(backoff.nextDelayMs()) }
        backoff.onRetryStarted()
        assertEquals(4_000L, backoff.nextDelayMs())
    }

    @Test fun successResetsAttemptsAndNotificationClearsPendingRetry() {
        repeat(4) {
            backoff.nextDelayMs()
            backoff.onRetryStarted()
        }
        backoff.reset()
        assertEquals(2_000L, backoff.nextDelayMs())
        backoff.reset()
        assertEquals(2_000L, backoff.nextDelayMs())
    }
}
