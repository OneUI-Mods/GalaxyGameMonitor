package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class DirectBootStorageTest {
    private val migration = PreferenceMigration()
    private val original = mapOf("fps" to 120)
    private var device = emptyMap<String, Int>()
    private var moves = 0
    private var opens = 0
    private var unlocked = true

    private fun read(move: () -> Boolean = { device = original; true }) = migration.read(
        "gpu_performance",
        open = { opens++; device },
        canMigrate = { unlocked },
        hasData = { it.isNotEmpty() },
        move = { moves++; move() },
    )

    @Test fun returnsReopenedPreferencesOnFirstReadAfterUnlock() {
        unlocked = false
        assertEquals(emptyMap<String, Int>(), read())
        assertEquals(0, moves)
        unlocked = true
        assertSame(original, read())
        assertEquals(3, opens)
        device = emptyMap()
        assertSame(device, read())
        assertEquals(1, moves)
    }

    @Test fun failedAndThrowingMovesAreRetried() {
        assertSame(device, read { false })
        assertSame(device, read { error("移行失敗") })
        assertSame(original, read())
        assertEquals(3, moves)
    }

    @Test fun preservesPreferencesWrittenDuringDirectBoot() {
        device = mapOf("fps" to 60)
        assertSame(device, read())
        assertEquals(0, moves)
    }

    @Test fun concurrentReadersNeverSeeThePreMigrationObject() {
        val moving = CountDownLatch(1)
        val allowMove = CountDownLatch(1)
        val first = FutureTask {
            read {
                moving.countDown()
                check(allowMove.await(5, TimeUnit.SECONDS))
                device = original
                true
            }
        }
        val second = FutureTask { read() }
        thread(isDaemon = true) { first.run() }
        assertEquals(true, moving.await(5, TimeUnit.SECONDS))
        thread(isDaemon = true) { second.run() }
        allowMove.countDown()
        assertSame(original, first.get(5, TimeUnit.SECONDS))
        assertSame(original, second.get(5, TimeUnit.SECONDS))
        assertEquals(1, moves)
    }
}
