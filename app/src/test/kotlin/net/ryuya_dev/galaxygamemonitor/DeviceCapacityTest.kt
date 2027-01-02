package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceCapacityTest {
    @Test fun procStatSumsEightFieldsAndExcludesIdleIoWaitAndDuplicateGuestTime() {
        assertEquals(0 to CpuTime(27, 36), parseProcStatLine("cpu0 1 2 3 4 5 6 7 8 900 1000"))
        assertEquals(12 to CpuTime(27, 36), parseProcStatLine("cpu12\t1  2 \t3 4\t5  6 7 8"))
        assertEquals(7 to CpuTime(0, 42), parseProcStatLine("cpu7 0 0 0 20 22 0 0 0  "))
    }

    @Test fun procStatRejectsAggregateShortAndMalformedRows() {
        for (line in listOf(
            "", "cpu", "cpu 1 2 3 4 5 6 7 8", "intr0 1 2 3 4 5 6 7 8",
            "cpu0 1 2 3 4 5 6 7  ", "cpu0x 1 2 3 4 5 6 7 8", "cpu0 1 2 3 4x 5 6 7 8",
            "cpu2147483648 1 2 3 4 5 6 7 8", "cpu1 1 2 3 4 5 6 7 9223372036854775808",
        )) {
            assertNull(line, parseProcStatLine(line))
        }
    }

    @Test fun clockTimeAcceptsWhitespaceAndIgnoresAdditionalColumns() {
        val expected = ClockTime(2_400_000, 5_000_000_000L)
        assertEquals(expected, parseClockTimeLine("2400000 5000000000"))
        assertEquals(expected, parseClockTimeLine("  \t2400000  \t 5000000000\tignored"))
        assertEquals(ClockTime(1, 0), parseClockTimeLine("\t1\t0  "))
    }

    @Test fun clockTimeRejectsMissingInvalidAndOverflowingNumbers() {
        for (line in listOf("", "  \t", "1000", "1000 \t", "1x 2", "1 2x", "1 9223372036854775808")) {
            assertNull(line, parseClockTimeLine(line))
        }
    }
}
