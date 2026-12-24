package net.ryuya_dev.galaxygamemonitor

import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import dev.ryuya.xposedkit.ProcessGuards
import io.github.libxposed.api.XposedInterface.HookHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class HotReloadAndCleanupTest {
    private fun hook(onUnhook: () -> Unit): HookHandle =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HookHandle::class.java)) { _, method, _ ->
            check(method.name == "unhook")
            onUnhook()
            null
        } as HookHandle

    @Test fun detachedOrderDialogDoesNotPreventRemainingUiCleanup() {
        val failure = IllegalArgumentException("View not attached to window manager")
        val calls = mutableListOf<String>()
        val errors = mutableListOf<Throwable>()
        releaseUiResources(
            dismissOrder = {
                calls += "order"
                throw failure
            },
            dismissDialog = { calls += "dialog" },
            removeMenus = listOf({ calls += "first" }, { calls += "second" }),
            onError = { errors += it },
        )
        assertEquals(listOf("order", "dialog", "first", "second"), calls)
        assertSame(failure, errors.single())
    }

    @Test fun dialogAndMenuFailuresAreReportedIndependently() {
        val calls = mutableListOf<String>()
        val errors = mutableListOf<Throwable>()
        val dialogFailure = IllegalArgumentException("View not attached to window manager")
        val menuFailure = IllegalStateException("メニューは破棄済みです")
        releaseUiResources(
            dismissOrder = { calls += "order" },
            dismissDialog = {
                calls += "dialog"
                throw dialogFailure
            },
            removeMenus = listOf(
                {
                    calls += "first"
                    throw menuFailure
                },
                { calls += "second" },
                { calls += "third" },
            ),
            onError = { errors += it },
        )
        assertEquals(listOf("order", "dialog", "first", "second", "third"), calls)
        assertEquals(listOf(dialogFailure, menuFailure), errors)
    }

    private fun verifyOldHooksReleasedOnce(reload: (PendingOldHooks) -> Unit) {
        val pending = PendingOldHooks()
        val calls = IntArray(3)
        pending.track(calls.indices.map { index -> hook { calls[index]++ } })
        reload(pending)
        assertEquals(listOf(1, 1, 1), calls.toList())
        assertEquals(0, pending.unhookAll())
        assertEquals(listOf(1, 1, 1), calls.toList())
    }

    @Test fun oldHooksAreReleasedOnEarlyReturn() {
        fun reload(pending: PendingOldHooks) {
            pending.unhookAfter { return }
        }
        verifyOldHooksReleasedOnce(::reload)
    }

    @Test fun oldHooksAreReleasedAndOriginalFailureIsPropagated() {
        verifyOldHooksReleasedOnce { pending ->
            val failure = IllegalStateException("フック登録失敗")
            val thrown = assertThrows(IllegalStateException::class.java) {
                pending.unhookAfter { throw failure }
            }
            assertSame(failure, thrown)
        }
    }

    @Test fun oldHooksAreReleasedAfterSuccessfulReload() {
        verifyOldHooksReleasedOnce { pending ->
            assertEquals("ready", pending.unhookAfter { "ready" })
        }
    }

    @Test fun unhookFailureDoesNotSkipOrRepeatOtherOldHooks() {
        val errors = mutableListOf<Throwable>()
        val failure = IllegalStateException("旧フックの解除失敗")
        val pending = PendingOldHooks { errors += it }
        val calls = IntArray(3)
        pending.track(calls.indices.map { index ->
            hook {
                calls[index]++
                if (index == 1) throw failure
            }
        })
        pending.unhookAfter { }
        assertSame(failure, errors.single())
        assertEquals(0, pending.unhookAll())
        assertEquals(listOf(1, 1, 1), calls.toList())
    }

    @Test fun failedInstallRollsBackHooksAndCleanupsInReverseOrder() {
        val released = mutableListOf<String>()
        val errors = mutableListOf<Throwable>()
        val transaction = HookTransaction { errors += it }
        val cleanupFailure = IllegalArgumentException("解放失敗")
        val installFailure = IllegalStateException("登録失敗")
        val thrown = assertThrows(IllegalStateException::class.java) {
            try {
                transaction.addCleanup { released += "session" }
                transaction.addHook(hook { released += "connection" })
                transaction.addCleanup {
                    released += "settings"
                    throw cleanupFailure
                }
                transaction.addHook(hook { released += "window" })
                throw installFailure
            } finally {
                transaction.rollback()
            }
        }
        assertSame(installFailure, thrown)
        assertSame(cleanupFailure, errors.single())
        transaction.rollback()
        assertEquals(listOf("window", "settings", "connection", "session"), released)
    }

    @Test fun waitingForReconnectRetainsCommittedHooksAndReleasesOldHooks() {
        val released = mutableListOf<String>()
        val transaction = HookTransaction()
        verifyOldHooksReleasedOnce { pending ->
            pending.unhookAfter {
                try {
                    transaction.addHook(hook { released += "connection" })
                    transaction.addCleanup { released += "session" }
                    transaction.commit()
                    return@unhookAfter
                } finally {
                    transaction.rollback()
                }
            }
        }
        assertTrue(released.isEmpty())
        transaction.releaseAll()
        assertEquals(listOf("session", "connection"), released)
    }

    @Test fun retiredGateAlwaysBypassesHookBody() {
        val gate = HotReloadGate()
        gate.track()
        var calls = 0
        fun invokeHook() = gate.runOrBypass({ "original" }) {
            calls++
            "modified"
        }
        assertEquals("modified", invokeHook())
        assertTrue(gate.tryRetire {})
        assertTrue(gate.isRetired)
        repeat(3) { assertEquals("original", invokeHook()) }
        assertEquals(1, calls)
    }

    @Test fun activeHookRejectsRetirementWithoutSavingOrCleaningUp() {
        val gate = HotReloadGate()
        gate.track()
        val events = mutableListOf<String>()
        gate.addRetireAction { events += "cleanup" }
        val attempt = FutureTask<Boolean> { gate.tryRetire { events += "save" } }
        gate.runOrBypass({ error("退避前に処理がスキップされました") }) {
            thread(isDaemon = true) { attempt.run() }
            assertFalse(attempt.get(5, TimeUnit.SECONDS))
        }
        assertFalse(gate.isRetired)
        assertTrue(events.isEmpty())
        assertTrue(gate.tryRetire { events += "save" })
        assertEquals(listOf("save", "cleanup"), events)
    }

    @Test fun onlyFirstPackageInNonIsolatedAppMainProcessIsEligible() {
        val target = DisplaySettings.GAME_BOOSTER
        fun eligible(
            process: String?,
            packageName: String = target,
            first: Boolean = true,
            isolated: Boolean = false,
        ) = ProcessGuards.isEligibleAppProcess(
            packageName, process, first, requireMainProcess = true, isolated = isolated,
        )

        assertTrue(eligible(target))
        assertFalse(eligible("$target:service"))
        assertFalse(eligible("system_server", packageName = "system_server"))
        assertFalse(eligible(target, isolated = true))
        assertFalse(eligible(target, first = false))
        assertFalse(eligible(null))
    }
}
