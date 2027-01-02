package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SdhmsRuleLifecycleTest {
    private val stack = Any()
    private val present = mutableListOf<Any>()
    private val inactive = Any()
    private var reject: Any? = null
    private val lifecycle = SdhmsRuleLifecycle(
        monitorOf = { stack },
        active = { it !== inactive },
        contains = { _, _, rule -> rule in present },
        add = { _, rule ->
            check(Thread.holdsLock(stack))
            check(rule !== reject)
            present.add(rule)
        },
    )

    @Test fun omittedRulesAreTrackedPerDomainUntilTheLastRestoreOrRemoval() {
        assertFalse(lifecycle.hasOmitted(ThermalDomain.GPU))
        lifecycle.change(stack) {
            lifecycle.remember("first", stack, ThermalDomain.GPU)
            lifecycle.remember("second", stack, ThermalDomain.GPU)
            lifecycle.remember("cpu", stack, ThermalDomain.CPU)
        }
        assertTrue(lifecycle.hasOmitted(ThermalDomain.GPU))
        assertTrue(lifecycle.hasOmitted(ThermalDomain.CPU))
        assertFalse(lifecycle.hasOmitted(ThermalDomain.NPU))
        assertTrue(lifecycle.forget("first", stack))
        assertTrue(lifecycle.hasOmitted(ThermalDomain.GPU))
        lifecycle.change(stack) { lifecycle.restore(stack, ThermalDomain.CPU) }
        assertFalse(lifecycle.hasOmitted(ThermalDomain.CPU))
        assertTrue(lifecycle.hasOmitted(ThermalDomain.GPU))
        assertTrue(lifecycle.forget("second", stack))
        assertFalse(lifecycle.hasOmitted(ThermalDomain.GPU))
    }

    @Test fun retireRestoresOnlyMissingActiveRulesWithoutNeedingANewHook() {
        present.add("existing")
        lifecycle.change(stack) {
            for (rule in listOf("first", inactive, "existing", "second", "removed")) {
                lifecycle.remember(rule, stack, ThermalDomain.GPU)
            }
            assertTrue(lifecycle.forget("removed", stack))
        }
        assertTrue(lifecycle.retire { throw it })
        assertEquals(listOf("existing", "first", "second"), present)
        lifecycle.change(stack) { error("退避後の変更は禁止") }
        assertTrue(lifecycle.retire { throw it })
        assertEquals(3, present.size)
    }

    @Test fun failedRestorationPreservesOwnershipAndDoesNotSkipOtherRules() {
        val rule = Any()
        lifecycle.change(stack) {
            lifecycle.remember(rule, stack, ThermalDomain.CPU)
            lifecycle.remember("other", stack, ThermalDomain.NPU)
        }
        reject = rule
        val failures = mutableListOf<Throwable>()
        assertFalse(lifecycle.retire { failures.add(it) })
        assertFalse(lifecycle.retired)
        assertTrue(lifecycle.hasOmitted(ThermalDomain.CPU))
        assertFalse(lifecycle.hasOmitted(ThermalDomain.NPU))
        assertEquals(1, failures.size)
        assertEquals(listOf("other"), present)
        reject = null
        assertTrue(lifecycle.retire { throw it })
        assertFalse(lifecycle.hasOmitted(ThermalDomain.CPU))
        assertEquals(listOf("other", rule), present)
    }

    @Test fun retirementCannotInterruptRemovalBeforeRemember() {
        val removed = CountDownLatch(1)
        val retiring = CountDownLatch(1)
        val rule = Any()
        present.add(rule)
        val change = FutureTask {
            lifecycle.change(stack) {
                present.remove(rule)
                removed.countDown()
                check(retiring.await(5, TimeUnit.SECONDS))
                assertTrue(lifecycle.remember(rule, stack, ThermalDomain.GPU))
            }
        }
        val retire = FutureTask {
            check(removed.await(5, TimeUnit.SECONDS))
            retiring.countDown()
            lifecycle.retire { throw it }
        }
        thread(isDaemon = true) { change.run() }
        thread(isDaemon = true) { retire.run() }
        change.get(5, TimeUnit.SECONDS)
        assertTrue(retire.get(5, TimeUnit.SECONDS))
        assertEquals(listOf(rule), present)
    }

    @Test fun disabledDomainRestoresItsOwnRulesBeforeRetirement() {
        lifecycle.change(stack) {
            lifecycle.remember("gpu", stack, ThermalDomain.GPU)
            lifecycle.remember("cpu", stack, ThermalDomain.CPU)
            lifecycle.restore(stack, ThermalDomain.CPU)
        }
        assertEquals(listOf("cpu"), present)
        assertTrue(lifecycle.retire { throw it })
        assertEquals(listOf("cpu", "gpu"), present)
    }

    @Test fun oldRulesAreRestoredBeforeNewSettingsAreApplied() {
        val rule = Any()
        lifecycle.change(stack) {
            lifecycle.remember(rule, stack, ThermalDomain.NPU)
            lifecycle.restore(stack, ThermalDomain.NPU)
        }
        assertEquals(listOf(rule), present)
        // 設定同期が成功した場合だけ改めて除外し、次の退避で再び復元する。
        lifecycle.change(stack) {
            assertTrue(present.remove(rule))
            lifecycle.remember(rule, stack, ThermalDomain.NPU)
        }
        assertTrue(lifecycle.retire { throw it })
        assertEquals(listOf(rule), present)
    }

    @Test fun performanceControlsStartAtAndroid16() {
        assertFalse(supportsPerformanceControls(35))
        assertTrue(supportsPerformanceControls(36))
        assertTrue(supportsPerformanceControls(37))
        assertTrue(supportsPerformanceControls(38))
    }
}
