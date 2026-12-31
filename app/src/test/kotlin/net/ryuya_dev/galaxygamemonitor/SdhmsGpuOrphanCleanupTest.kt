package net.ryuya_dev.galaxygamemonitor

import java.util.Base64
import net.ryuya_dev.galaxygamemonitor.SdhmsGpuOrphanCleanup.RootResult
import net.ryuya_dev.galaxygamemonitor.SdhmsGpuOrphanCleanup.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
            SdhmsGpuOrphanCleanup.parseActiveRequests(snapshot)?.requests,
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

    private val orphan = "12/6  22:43:05.804 | 8470 | 35917055 | N/A(1718588) => [GPUMaxFreq  500]    #com.sec.android.sdhms[N/A]"
    private val gos = "12/6  23:14:14.567 | 9994 | 50025011 | N/A(4702) => [CPUMaxFreq  1267200]    #com.samsung.android.game.gos[N/A]"
    private val released = RootResult(0, "SDHMS_GPU_ROOT_OK\nRELEASED 35917055\n")

    private fun table(vararg rows: String) = listOf(
        "=".repeat(67),
        "REQ TIME           | PID    | REQID         | TIMEOUT => REQ_INFO",
        "-".repeat(67),
        *rows,
        "=".repeat(67),
    ).joinToString("\n")

    private fun snapshot(
        vararg rows: String,
        hal: Int = 800,
        gosPids: String = "",
        plain: Boolean = false,
    ): RootResult {
        val text = table(*rows)
        val payload = if (plain) text else Base64.getEncoder().encodeToString(text.toByteArray())
            .chunked(64).joinToString("\n")
        return RootResult(0, "SDHMS_GPU_ROOT_OK\nHAL_PID $hal\nGOS_PIDS $gosPids\n****HyPerDump****\n$payload\n****HyPerDump****\n")
    }

    private fun checkSequence(expected: Status, vararg results: RootResult): List<String> {
        val commands = mutableListOf<String>()
        val status = SdhmsGpuOrphanCleanup.inspectAndRelease(7777) { command ->
            commands.add(command)
            results[commands.lastIndex]
        }
        assertEquals(expected, status)
        assertEquals(results.size, commands.size)
        return commands
    }

    @Test fun validatesPlainAndWrappedBase64WithTheSameRules() {
        val multiple = orphan.replace("[GPUMaxFreq  500]", "[GPUMaxFreq  500] [CPUMaxFreq  1497600]")
        for (plain in listOf(false, true)) {
            checkSequence(Status.CLEARED, snapshot(multiple, plain = plain), released, snapshot(plain = plain))
            checkSequence(Status.FAILED, snapshot(orphan.replace("500]", "500"), plain = plain))
        }
    }

    @Test fun rejectsIncompleteOrAmbiguousTablesBeforeAnyRelease() {
        val valid = table(orphan)
        assertNull(SdhmsGpuOrphanCleanup.parseActiveRequests(valid.replace("REQID", "TOKEN")))
        assertNull(SdhmsGpuOrphanCleanup.parseActiveRequests(valid.replace("-", "")))
        assertNull(SdhmsGpuOrphanCleanup.parseActiveRequests(valid.substringBeforeLast('\n')))
        assertNull(SdhmsGpuOrphanCleanup.parseActiveRequests("hyper busy now\n$valid"))
        checkSequence(Status.FAILED, snapshot(orphan, "invalid"))
        checkSequence(Status.FAILED, snapshot(orphan, orphan.replace("com.sec.android.sdhms", "other")))
        checkSequence(Status.FAILED, snapshot(orphan, gos.replace("50025011", "50025012")))
        checkSequence(Status.FAILED, snapshot(orphan, gosPids = "111 invalid"))
        val before = snapshot(orphan)
        checkSequence(Status.FAILED, before.copy(output = before.output + "****HyPerDump****\n"))
        checkSequence(Status.FAILED, before.copy(output = before.output.replace("****HyPerDump****\n", "****HyPerDump****\n!")))
        checkSequence(Status.ROOT_REQUIRED, RootResult(1, ""))
    }

    @Test fun excludesLiveOwnersOtherProcessesTimedRequestsAndHistory() {
        checkSequence(Status.CLEAN, snapshot(
            orphan.replace("8470", "7777"),
            gos,
            orphan.replace("35917055", "35900104").replace("N/A(", "1000("),
            orphan.replace("35917055", "35891630").replace("sdhms[", "sdhms:worker["),
            gosPids = "1234 9994",
        ))
        assertEquals(emptySet<Int>(), SdhmsGpuOrphanCleanup.parseActiveRequests(table() + "\n" + table(orphan))?.ids)
    }

    @Test fun checksProtocolAndProcessBeforeEachIndividualRelease() {
        val both = RootResult(0, released.output + "RELEASED 50025011\n")
        val commands = checkSequence(Status.CLEARED, snapshot(orphan, gos), both, snapshot())
        val command = commands[1]
        val calls = command.lines().map(String::trim).filter { it.startsWith("/system/bin/service call") }
        val prefix = "/system/bin/service call 'vendor.samsung.hardware.hyper.ISehHyPer/default' 2 i32"
        assertEquals(listOf("$prefix 8470 i32 5 >/dev/null", "$prefix 9994 i32 8 >/dev/null"), calls)
        assertTrue(command.contains("/proc/800/maps"))
        assertTrue(command.contains("libSamsungHyper|libhyper"))
        assertTrue(command.contains("hyper-V2-ndk"))
        assertTrue(command.indexOf("16777215") in 0 until command.indexOf(prefix))
        for (pid in listOf(8470, 9994)) {
            val guard = command.substringAfter("if [ ! -d /proc/$pid ]").substringBefore("$prefix $pid ")
            assertTrue(guard.contains("pidof 'com.sec.android.sdhms'"))
            assertTrue(guard.contains("dumpsys --pid"))
            assertTrue(guard.contains("/proc/$pid/stat"))
            assertTrue(guard.contains("kill -0 $pid"))
        }
        assertEquals(commands.first(), commands.last())
    }

    @Test fun checksEveryActiveIdAndFailsOnRestartOrIncompletePostDump() {
        val before = snapshot(orphan)
        checkSequence(Status.CLEARED, before, released, before, snapshot())
        val reassigned = snapshot(orphan.replace("sdhms[", "other[").replace("N/A(", "500("))
        checkSequence(Status.FAILED, before, released, reassigned, reassigned)
        checkSequence(Status.FAILED, before, released, snapshot(orphan, hal = 801))
        checkSequence(Status.FAILED, before, released, snapshot(hal = 801))
        checkSequence(Status.FAILED, before, released, snapshot("invalid"))
        checkSequence(Status.FAILED, before, released.copy(exitCode = 3), snapshot())
        checkSequence(Status.FAILED, before, RootResult(1, "SDHMS_GPU_ROOT_OK\n"))
    }

    @Test fun rejectsOverflowNegativeSlotsAndOversizedBatches() {
        fun id(pid: Int, slot: Int): Int {
            val sum = pid.toLong() + slot
            return (sum * (sum + 1) / 2 + slot).toInt()
        }
        assertEquals(0, SdhmsGpuOrphanCleanup.releaseSlot(46340, id(46340, 0)))
        assertNull(SdhmsGpuOrphanCleanup.releaseSlot(46340, id(46340, 1)))
        assertNull(SdhmsGpuOrphanCleanup.releaseSlot(8471, id(8470, 0)))
        assertNull(SdhmsGpuOrphanCleanup.releaseSlot(8470, -1))
        val batch = Array(33) { orphan.replace("35917055", id(8470, it).toString()) }
        checkSequence(Status.FAILED, snapshot(*batch))
    }
}
