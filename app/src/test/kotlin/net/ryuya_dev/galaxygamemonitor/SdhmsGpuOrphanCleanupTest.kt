package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SdhmsGpuOrphanCleanupTest {
    @Test fun readsUntimedSdhmsAndGosRequestsIncludingSingleDigitDates() {
        val snapshot = """
            ================================================
            REQ TIME           | PID    | REQID         | TIMEOUT => REQ_INFO
            ------------------------------------------------
            01/15 12:30:00.100 | 17500  |    153221270  | N/A(295) => [GPUMaxFreq  1200]     #com.sec.android.sdhms[N/A]
            12/6  22:43:05.804 |  8470  |     35917055  | N/A(1718588) => [GPUMaxFreq  500]     #com.sec.android.sdhms[N/A]
            12/6  22:43:05.803 |  8470  |     35900104  | N/A(1718589) => [CPUMaxFreq  1497600]     #com.sec.android.sdhms[N/A]
            1/6   9:05:01.100  |  8470  |     35891630  | N/A(1722576) => [NPUMaxFreq  1]     #com.sec.android.sdhms[N/A]
            12/6  23:14:14.567 |  9994  |     50025011  | N/A(4702) => [CPUMaxFreq  1267200]     #com.samsung.android.game.gos[N/A]
            01/15 12:30:00.100 | 12000  |    72066021  | 2000(295) => [GPUMaxFreq  422]     #com.sec.android.sdhms[N/A]
            12/6  22:43:45.531 |  2068  |      2349127  | N/A(1676960) => [TID_LOW_LATENCY  1]     #android.hardware.power.samsung-service[N/A]
            ================================================
            01/15 12:30:00.100 | 12000  |    72066024  | N/A(295) => [GPUMaxFreq  422]     #com.sec.android.sdhms[N/A]
        """.trimIndent()
        assertEquals(
            listOf(
                SdhmsGpuOrphanCleanup.Request(17500, 153221270, "com.sec.android.sdhms", "[GPUMaxFreq  1200]"),
                SdhmsGpuOrphanCleanup.Request(8470, 35917055, "com.sec.android.sdhms", "[GPUMaxFreq  500]"),
                SdhmsGpuOrphanCleanup.Request(8470, 35900104, "com.sec.android.sdhms", "[CPUMaxFreq  1497600]"),
                SdhmsGpuOrphanCleanup.Request(8470, 35891630, "com.sec.android.sdhms", "[NPUMaxFreq  1]"),
                SdhmsGpuOrphanCleanup.Request(9994, 50025011, "com.samsung.android.game.gos", "[CPUMaxFreq  1267200]"),
            ),
            SdhmsGpuOrphanCleanup.parseActiveRequests(snapshot),
        )
    }

    @Test fun requiresACompleteActiveList() {
        assertNull(SdhmsGpuOrphanCleanup.parseActiveRequests("REQ TIME | PID"))
    }

    @Test fun derivesReleaseSlotFromConfirmedHalEncoding() {
        assertEquals(5, SdhmsGpuOrphanCleanup.releaseSlot(12000, 72066020))
        assertEquals(5, SdhmsGpuOrphanCleanup.releaseSlot(17500, 153221270))
        assertEquals(5, SdhmsGpuOrphanCleanup.releaseSlot(8470, 35917055))
        assertEquals(3, SdhmsGpuOrphanCleanup.releaseSlot(8470, 35900104))
        assertEquals(2, SdhmsGpuOrphanCleanup.releaseSlot(8470, 35891630))
        assertEquals(27, SdhmsGpuOrphanCleanup.releaseSlot(8470, 36103780))
        assertNull(SdhmsGpuOrphanCleanup.releaseSlot(12000, 72066021))
        assertNull(SdhmsGpuOrphanCleanup.releaseSlot(0, 72066020))
    }
}
