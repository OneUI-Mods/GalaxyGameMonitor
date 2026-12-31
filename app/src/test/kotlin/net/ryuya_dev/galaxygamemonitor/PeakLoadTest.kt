package net.ryuya_dev.galaxygamemonitor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PeakLoadTest {
    @get:Rule val directory = TemporaryFolder()

    private val policies = listOf(
        CpuPolicy(File("policy0"), 3_628_800, mapOf(0 to 741, 1 to 741)),
        CpuPolicy(File("policy6"), 4_742_400, mapOf(2 to 1024)),
    )
    private val before = (0..2).associateWith { CpuTime(100, 200) }
    private val fullyBusy = (0..2).associateWith { CpuTime(200, 300) }

    @Test fun allCoresAtTheirPeakAreOneHundredPercent() {
        assertEquals(100.0, PeakLoad.cpu(policies, before, fullyBusy, listOf(1.0, 1.0))!!, 0.001)
    }

    @Test fun throttledAndOfflineCoresStillCountTowardThePeak() {
        val after = mapOf(0 to CpuTime(150, 300), 1 to CpuTime(170, 300))
        val expected = 100 * (741 * 0.5 * 0.5 + 741 * 0.7 * 0.5) / (741 + 741 + 1024)
        assertEquals(expected, PeakLoad.cpu(policies, before, after, listOf(0.5, 1.0))!!, 0.001)
    }

    @Test fun discoveryUsesSchedulerWeightsOnlyWhenAllCoresReportThem() {
        val cpu = directory.newFolder("cpu")
        fun write(path: String, value: String) {
            File(cpu, path).also { checkNotNull(it.parentFile).mkdirs() }.writeText(value)
        }
        write("cpufreq/policy0/related_cpus", "0 1\n")
        write("cpufreq/policy0/cpuinfo_max_freq", "3628800\n")
        write("cpufreq/policy6/related_cpus", "2\n")
        write("cpufreq/policy6/cpuinfo_max_freq", "4742400\n")
        write("cpu0/cpu_capacity", "741\n")
        write("cpu2/cpu_capacity", "1024\n")
        val fallback = CpuPolicy.discover(cpu)
        assertEquals(listOf(mapOf(0 to 3_628_800L, 1 to 3_628_800L), mapOf(2 to 4_742_400L)),
            fallback.map { it.coreCapacities })
        val onlyCpu1Busy = before + (1 to CpuTime(200, 300))
        val usage = PeakLoad.cpu(fallback, before, onlyCpu1Busy, listOf(1.0, 1.0))
        assertEquals(100.0 * 3_628_800 / (2 * 3_628_800 + 4_742_400), usage!!, 0.001)

        write("cpu1/cpu_capacity", "741\n")
        assertEquals(policies.map { it.coreCapacities }, CpuPolicy.discover(cpu).map { it.coreCapacities })
    }

    @Test fun clockResidencyUsesCounterDeltas() {
        val before = listOf(ClockTime(1_000, 80), ClockTime(2_000, 20))
        val after = listOf(ClockTime(1_000, 90), ClockTime(2_000, 50))
        assertEquals(0.875, PeakLoad.averageClock(before, after, 2_000)!!, 0.001)
        assertNull(PeakLoad.averageClock(after, before, 2_000))
    }

    @Test fun cpuUsageIsMeasuredWithoutClockOrCapacityWeighting() {
        val after = mapOf(
            0 to CpuTime(150, 300),
            1 to CpuTime(180, 400),
            2 to CpuTime(99, 300),
            3 to CpuTime(100, 200),
        )
        assertEquals(100.0 * (50 + 80) / (100 + 200), CpuTime.usage(before, after)!!, 0.001)
        assertNull(CpuTime.usage(before, before))
    }

    @Test fun discoversThreeClustersAndRejectsPartialOrOverlappingCpuLists() {
        val cpu = directory.newFolder("cpu")
        assertEquals(emptyList<CpuPolicy>(), CpuPolicy.discover(cpu))
        fun policy(index: Int, cores: String, peak: Long): File {
            val path = File(cpu, "cpufreq/policy$index").apply { mkdirs() }
            File(path, "cpuinfo_max_freq").writeText(peak.toString())
            return File(path, "related_cpus").apply { writeText(cores) }
        }
        policy(0, "0 1 2 3", 1_800_000L)
        policy(4, "4 5 6", 2_400_000L)
        val big = policy(7, "7", 3_000_000L)
        val discovered = CpuPolicy.discover(cpu)
        assertEquals(listOf(1_800_000L, 2_400_000L, 3_000_000L), discovered.map { it.peakKHz })
        assertEquals(mapOf(7 to 3_000_000L), discovered.last().coreCapacities)
        big.writeText("6 7")
        assertEquals(emptyList<CpuPolicy>(), CpuPolicy.discover(cpu))
        big.writeText("7 unknown")
        assertEquals(emptyList<CpuPolicy>(), CpuPolicy.discover(cpu))
    }

    @Test fun fallsBackToBusyTimeWhenPoliciesMissAnActiveCore() {
        val after = fullyBusy + (3 to CpuTime(200, 300))
        val start = before + (3 to CpuTime(100, 200))
        assertNull(PeakLoad.cpu(policies, start, after, listOf(1.0, 1.0)))
        assertEquals(100.0, CpuTime.usage(start, after)!!, 0.001)
    }
}
