package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatteryPowerTest {
    @Test
    fun displaysBatteryDischargeAsPositiveWatts() {
        assertEquals(60, batteryDischargeTenthsW(4_000, -1_500_000))
    }

    @Test
    fun displaysChargingAsNegativeWatts() {
        assertEquals(-128, batteryDischargeTenthsW(4_460, 2_873_437))
    }

    @Test
    fun keepsZeroAndRejectsUnavailableReadings() {
        assertEquals(0, batteryDischargeTenthsW(4_000, 0))
        assertNull(batteryDischargeTenthsW(4_000, Int.MIN_VALUE))
        assertNull(batteryDischargeTenthsW(0, -1_500_000))
    }

    @Test
    fun roundsMicrovoltsToNearestMillivolt() {
        assertEquals(4_123, normalizeBatteryVoltageMv(4_123_499L))
        assertEquals(4_124, normalizeBatteryVoltageMv(4_123_500L))
    }

    @Test
    fun acceptsMillivoltsAndBothInclusiveVoltageRanges() {
        assertEquals(4_123, normalizeBatteryVoltageMv(4_123L))
        assertEquals(2_000, normalizeBatteryVoltageMv(2_000L))
        assertEquals(20_000, normalizeBatteryVoltageMv(20_000L))
        assertEquals(2_000, normalizeBatteryVoltageMv(2_000_000L))
        assertEquals(20_000, normalizeBatteryVoltageMv(20_000_000L))
    }

    @Test
    fun rejectsVoltagesOutsideBothRangesBeforeRounding() {
        for (raw in listOf(Long.MIN_VALUE, 0L, 1_999L, 20_001L, 1_999_999L, 20_000_001L, Long.MAX_VALUE)) {
            assertNull("raw=$raw", normalizeBatteryVoltageMv(raw))
        }
    }

    @Test
    fun prefersNonzeroAverageCurrent() {
        assertEquals(BatteryCurrentReading(-750_000, averaged = true), selectBatteryCurrentUa(-750_000, null))
        assertEquals(BatteryCurrentReading(1, averaged = true), selectBatteryCurrentUa(1, -500_000))
    }

    @Test
    fun usesInstantaneousCurrentWhenAverageIsUnavailable() {
        assertEquals(BatteryCurrentReading(-42_000, averaged = false), selectBatteryCurrentUa(null, -42_000))
        assertEquals(BatteryCurrentReading(0, averaged = false), selectBatteryCurrentUa(Int.MIN_VALUE, 0))
    }

    @Test
    fun replacesZeroAverageAtOrAboveOneHundredMilliampsInEitherDirection() {
        for (nowUa in listOf(-750_000, -100_000, 100_000, 750_000)) {
            assertEquals(BatteryCurrentReading(nowUa, averaged = false), selectBatteryCurrentUa(0, nowUa))
        }
    }

    @Test
    fun keepsZeroAverageForBypassChargingOrUnavailableInstantaneousCurrent() {
        for (nowUa in listOf(-99_999, 0, 99_999, null, Int.MIN_VALUE)) {
            assertEquals(BatteryCurrentReading(0, averaged = true), selectBatteryCurrentUa(0, nowUa))
        }
    }

    @Test
    fun rejectsAllCombinationsOfUnavailableCurrents() {
        assertNull(selectBatteryCurrentUa(null, null))
        assertNull(selectBatteryCurrentUa(null, Int.MIN_VALUE))
        assertNull(selectBatteryCurrentUa(Int.MIN_VALUE, null))
        assertNull(selectBatteryCurrentUa(Int.MIN_VALUE, Int.MIN_VALUE))
    }
}
