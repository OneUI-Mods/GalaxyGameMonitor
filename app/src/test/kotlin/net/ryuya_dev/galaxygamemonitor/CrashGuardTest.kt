package net.ryuya_dev.galaxygamemonitor

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** CrashGuard の連続クラッシュ抑止・ExitInfo 判定・自動解除・手動リセットを検証する単体テスト。 */
class CrashGuardTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val genV1 = CrashGuard.Generation(
        moduleVersion = 51,
        hostVersion = 1000L,
        buildFingerprint = "samsung/e3q/e3q:17/BP3A/1:user/release-keys",
    )

    @Test fun onlyHealthyStartsWithoutResetsSkipStatusReports() {
        val healthy = CrashGuard.ArmResult(
            allowed = true, blocked = false, crashCount = 0, reason = "", resetEpoch = 4L,
        )
        assertFalse(healthy.shouldReportStatus)
        assertTrue(healthy.copy(allowed = false, blocked = true).shouldReportStatus)
        assertTrue(healthy.copy(crashCount = 1).shouldReportStatus)
        assertTrue(healthy.copy(resetByGeneration = true).shouldReportStatus)
        assertTrue(healthy.copy(resetByEpoch = true).shouldReportStatus)
    }

    @Test fun resetReportsCommitResultAndRestoresMemoryOnFailure() {
        val host = CrashGuardStore.managedHosts.first()
        val original = mapOf<String, Any>(
            "reset_epoch" to 2L,
            "blocked_$host" to true,
            "count_$host" to 3,
            "reason_$host" to "crash",
        )
        val values = original.toMutableMap()
        var success = false
        val editor = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "putLong", "putBoolean", "putInt", "putString" -> {
                    // commit が失敗しても値がメモリ上で更新される状況を再現する。
                    values[args[0] as String] = args[1]
                    proxy
                }
                "remove" -> {
                    values.remove(args[0] as String)
                    proxy
                }
                "commit" -> success
                "apply" -> null
                else -> error(method.name)
            }
        } as SharedPreferences.Editor
        val prefs = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getAll" -> values.toMap()
                "getLong" -> values[args[0]] ?: args[1]
                "edit" -> editor
                else -> error(method.name)
            }
        } as SharedPreferences
        assertFalse(CrashGuardStore.resetPreferences(prefs))
        assertEquals(original, values)
        success = true
        assertTrue(CrashGuardStore.resetPreferences(prefs))
        assertEquals(3L, values["reset_epoch"])
        assertEquals(false, values["blocked_$host"])
        assertFalse("reason_$host" in values)
    }

    @Test fun serializesReadsAndWritesAcrossInstancesForTheSameHost() {
        val start = CountDownLatch(1)
        val workers = List(6) { index ->
            val guard = CrashGuard(tempFolder.root, "host")
            FutureTask {
                start.await()
                repeat(24) { step ->
                    if (index % 2 == 0) {
                        assertTrue(guard.evaluateAndArm(genV1, 101, 1_000L + step, emptyList()).allowed)
                    } else {
                        val state = guard.readState()
                        assertTrue(!state.hasGeneration || state.inFlightPid == 101)
                    }
                }
            }.also { task -> thread(isDaemon = true) { task.run() } }
        }
        start.countDown()
        workers.forEach { it.get(10, TimeUnit.SECONDS) }
        assertEquals(101, CrashGuard(tempFolder.root, "host").readState().inFlightPid)
    }

    @Test fun unchangedBlockDoesNotRewriteStateAndOldEpochCannotRestoreIt() {
        val guard = CrashGuard(tempFolder.root, "host", maxCrashes = 1)
        guard.evaluateAndArm(genV1, 101, 1_000L, emptyList(), 2L)
        val blocked = guard.evaluateAndArm(genV1, 102, 2_000L, emptyList())
        assertTrue(blocked.blocked)
        val file = File(tempFolder.root, "guard_host.properties")
        assertTrue(file.setLastModified(1_000L))
        val repeated = guard.evaluateAndArm(genV1, 103, 3_000L, emptyList(), 2L)
        assertEquals(blocked, repeated)
        assertEquals(1_000L, file.lastModified())
        assertEquals(2L, repeated.resetEpoch)
        assertTrue(CrashGuardStore.acceptsReport(repeated.resetEpoch, 2L))
        assertFalse(CrashGuardStore.acceptsReport(repeated.resetEpoch, 3L))
        assertFalse(CrashGuardStore.acceptsReport(0L, 3L))
        assertTrue(guard.evaluateAndArm(genV1, 103, 3_000L, emptyList(), 3L).allowed)
    }

    @Test fun hotReloadArmsSamePidBeforeOldReportAndNextCrash() {
        val old = CrashGuard(tempFolder.root, "host")
        old.evaluateAndArm(genV1, 101, 1_000L, emptyList())
        assertTrue(old.markHealthy(101))
        val next = CrashGuard(tempFolder.root, "host")
        val updated = genV1.copy(moduleVersion = genV1.moduleVersion + 1)
        assertTrue(next.evaluateAndArm(updated, 101, 2_000L, emptyList()).resetByGeneration)
        old.syncResetEpoch(genV1, 101, 1_000L, 9L)
        old.cancelHealthyTimer()
        assertFalse(old.markHealthy(101))
        val state = next.readState()
        assertTrue(state.inFlight)
        assertEquals(101, state.inFlightPid)
        assertEquals(updated.moduleVersion, state.moduleVersion)
        assertEquals(0L, state.resetEpoch)
        assertEquals(1, next.evaluateAndArm(updated, 102, 3_000L, emptyList()).crashCount)
    }

    @Test fun delayedResetDoesNotRearmHealthyProcess() {
        val guard = CrashGuard(tempFolder.root, "host")
        guard.evaluateAndArm(genV1, 101, 1_000L, emptyList())
        assertTrue(guard.markHealthy(101))
        guard.syncResetEpoch(genV1, 101, 1_000L, 4L)
        assertFalse(guard.readState().inFlight)
        assertEquals(4L, guard.readState().resetEpoch)
    }

    @Test fun blocksAfterThreeConsecutiveUnhealthyCrashesWithinWindow() {
        val guard = CrashGuard(tempFolder.root, "com.sec.android.sdhms")
        val t0 = 1_700_000_000_000L

        // 1 回目の起動（正常に arm）
        val r1 = guard.evaluateAndArm(genV1, currentPid = 101, nowMs = t0, exits = emptyList())
        assertTrue(r1.allowed)
        assertEquals(0, r1.crashCount)

        // 2 回目の起動（PID 101 が healthy 未到達のまま終了 → クラッシュ 1 件目）
        val r2 = guard.evaluateAndArm(genV1, currentPid = 102, nowMs = t0 + 10_000L, exits = emptyList())
        assertTrue(r2.allowed)
        assertEquals(1, r2.crashCount)

        // 3 回目の起動（PID 102 が healthy 未到達 → クラッシュ 2 件目）
        val r3 = guard.evaluateAndArm(genV1, currentPid = 103, nowMs = t0 + 20_000L, exits = emptyList())
        assertTrue(r3.allowed)
        assertEquals(2, r3.crashCount)

        // 4 回目の起動（PID 103 が healthy 未到達 → クラッシュ 3 件目で自動抑止）
        val r4 = guard.evaluateAndArm(genV1, currentPid = 104, nowMs = t0 + 30_000L, exits = emptyList())
        assertFalse(r4.allowed)
        assertTrue(r4.blocked)
        assertEquals(3, r4.crashCount)
        assertEquals("unhealthy_previous_pid", r4.reason)

        // 5 回目以降もブロックが継続する
        val r5 = guard.evaluateAndArm(genV1, currentPid = 105, nowMs = t0 + 40_000L, exits = emptyList())
        assertFalse(r5.allowed)
        assertTrue(r5.blocked)
    }

    @Test fun repeatedSystemExitsBeforeHealthyDoNotCountOrBlock() {
        for (reason in listOf(
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_FREEZER,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        )) {
            val guard = CrashGuard(tempFolder.newFolder(), "com.samsung.android.game.gos")
            val start = 1_700_000_000_000L
            assertTrue(guard.evaluateAndArm(genV1, 100, start, emptyList()).allowed)
            repeat(CrashGuard.MAX_CRASHES + 1) { index ->
                val pid = 100 + index
                val exit = CrashGuard.ExitRecord(
                    pid, reason, ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
                    timestampMs = start + index * 5_000L + 4_000L,
                )
                assertTrue(guard.readState().inFlight)
                val result = guard.evaluateAndArm(genV1, pid + 1, exit.timestampMs + 1_000L, listOf(exit))
                assertEquals("終了理由 $reason", 0, result.crashCount)
                assertTrue(result.allowed)
                assertFalse(result.blocked)
            }
        }
    }

    @Test fun crashNativeCrashAndForegroundAnrsRemainStrictCrashExits() {
        val foreground = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        val service = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
        val cached = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        for ((reason, importance) in listOf(
            ApplicationExitInfo.REASON_CRASH to cached,
            ApplicationExitInfo.REASON_CRASH_NATIVE to cached,
            ApplicationExitInfo.REASON_ANR to foreground,
            ApplicationExitInfo.REASON_ANR to service,
        )) {
            val exit = CrashGuard.ExitRecord(101, reason, importance, 1_700_000_000_000L)
            assertTrue(CrashGuard.isCrashExit(exit))
            assertFalse(CrashGuard.isBenignExit(exit))
        }
    }

    @Test fun countsCrashNativeAndForegroundAnrButIgnoresBenignAndBackgroundAnr() {
        val guard = CrashGuard(tempFolder.root, "com.samsung.android.game.gos")
        val t0 = 1_700_000_000_000L

        // 起動 1 → healthy 到達後に REASON_CRASH
        assertTrue(guard.evaluateAndArm(genV1, 201, t0, emptyList()).allowed)
        assertTrue(guard.markHealthy(201))

        val r2 = guard.evaluateAndArm(
            genV1,
            202,
            t0 + 30_000L,
            listOf(
                CrashGuard.ExitRecord(
                    pid = 201,
                    reason = ApplicationExitInfo.REASON_CRASH,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                    timestampMs = t0 + 25_000L,
                ),
            ),
        )
        assertTrue(r2.allowed)
        assertEquals(1, r2.crashCount)

        // PID 202 が通常終了（REASON_USER_REQUESTED）→ 誤計上しない
        val r3 = guard.evaluateAndArm(
            genV1,
            203,
            t0 + 40_000L,
            listOf(
                CrashGuard.ExitRecord(
                    pid = 202,
                    reason = ApplicationExitInfo.REASON_USER_REQUESTED,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                    timestampMs = t0 + 35_000L,
                ),
            ),
        )
        assertTrue(r3.allowed)
        assertEquals(1, r3.crashCount)

        // PID 203 がバックグラウンド ANR → 誤計上しない
        val r4 = guard.evaluateAndArm(
            genV1,
            204,
            t0 + 50_000L,
            listOf(
                CrashGuard.ExitRecord(
                    pid = 203,
                    reason = ApplicationExitInfo.REASON_ANR,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
                    timestampMs = t0 + 45_000L,
                ),
            ),
        )
        assertTrue(r4.allowed)
        assertEquals(1, r4.crashCount)

        // PID 204 が REASON_CRASH_NATIVE → 計上 (2 件目)
        val r5 = guard.evaluateAndArm(
            genV1,
            205,
            t0 + 60_000L,
            listOf(
                CrashGuard.ExitRecord(
                    pid = 204,
                    reason = ApplicationExitInfo.REASON_CRASH_NATIVE,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
                    timestampMs = t0 + 55_000L,
                ),
            ),
        )
        assertTrue(r5.allowed)
        assertEquals(2, r5.crashCount)

        // PID 205 がフォアグラウンドサービス ANR → 計上 (3 件目でブロック)
        val r6 = guard.evaluateAndArm(
            genV1,
            206,
            t0 + 70_000L,
            listOf(
                CrashGuard.ExitRecord(
                    pid = 205,
                    reason = ApplicationExitInfo.REASON_ANR,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
                    timestampMs = t0 + 65_000L,
                ),
            ),
        )
        assertFalse(r6.allowed)
        assertTrue(r6.blocked)
        assertEquals(3, r6.crashCount)
    }

    @Test fun expiresOldCrashesOutsideSixHundredSecondWindow() {
        val guard = CrashGuard(tempFolder.root, "com.sec.android.sdhms")
        val t0 = 1_700_000_000_000L

        assertTrue(guard.evaluateAndArm(genV1, 301, t0, emptyList()).allowed)
        assertEquals(1, guard.evaluateAndArm(genV1, 302, t0 + 10_000L, emptyList()).crashCount)
        assertEquals(2, guard.evaluateAndArm(genV1, 303, t0 + 20_000L, emptyList()).crashCount)

        // 600 秒超経過した後のクラッシュでは過去 2 件が失効し 1 件目に戻る
        val r4 = guard.evaluateAndArm(genV1, 304, t0 + 700_000L, emptyList())
        assertTrue(r4.allowed)
        assertEquals(1, r4.crashCount)
    }

    @Test fun autoResetsOnGenerationUpdateAndRecordsSubsequentCrash() {
        val guard = CrashGuard(tempFolder.root, "com.sec.android.sdhms")
        val t0 = 1_700_000_000_000L

        // ブロック状態まで進める
        guard.evaluateAndArm(genV1, 401, t0, emptyList())
        guard.evaluateAndArm(genV1, 402, t0 + 1_000L, emptyList())
        guard.evaluateAndArm(genV1, 403, t0 + 2_000L, emptyList())
        assertFalse(guard.evaluateAndArm(genV1, 404, t0 + 3_000L, emptyList()).allowed)

        // モジュール更新で自動解除され、新世代情報が保存されること
        val genV2 = genV1.copy(moduleVersion = 52)
        val afterUpdate = guard.evaluateAndArm(genV2, 405, t0 + 4_000L, emptyList())
        assertTrue(afterUpdate.allowed)
        assertTrue(afterUpdate.resetByGeneration)
        assertEquals(0, afterUpdate.crashCount)

        // 更新直後の初回クラッシュが世代ズレで消されず正しく 1 件として記録されること
        val nextCrash = guard.evaluateAndArm(genV2, 406, t0 + 5_000L, emptyList())
        assertTrue(nextCrash.allowed)
        assertFalse(nextCrash.resetByGeneration)
        assertEquals(1, nextCrash.crashCount)

        // ホスト版変更・Build.FINGERPRINT 変更でも同様に自動解除されること
        val afterHostUpdate = guard.evaluateAndArm(genV2.copy(hostVersion = 2000L), 407, t0 + 6_000L, emptyList())
        assertTrue(afterHostUpdate.resetByGeneration)
        assertEquals(0, afterHostUpdate.crashCount)

        val afterFpUpdate = guard.evaluateAndArm(
            genV2.copy(hostVersion = 2000L, buildFingerprint = "samsung/e3q/e3q:17/BP3A/2:user/release-keys"),
            408,
            t0 + 7_000L,
            emptyList(),
        )
        assertTrue(afterFpUpdate.resetByGeneration)
        assertEquals(0, afterFpUpdate.crashCount)
    }

    @Test fun manualResetEpochUnblocksWithoutErasingGeneration() {
        val guard = CrashGuard(tempFolder.root, "com.samsung.android.game.gametools")
        val t0 = 1_700_000_000_000L

        guard.evaluateAndArm(genV1, 501, t0, emptyList())
        guard.evaluateAndArm(genV1, 502, t0 + 1_000L, emptyList())
        guard.evaluateAndArm(genV1, 503, t0 + 2_000L, emptyList())
        assertFalse(guard.evaluateAndArm(genV1, 504, t0 + 3_000L, emptyList()).allowed)

        // resetEpoch=1 で手動解除
        val reset = guard.evaluateAndArm(genV1, 505, t0 + 4_000L, emptyList(), remoteResetEpoch = 1L)
        assertTrue(reset.allowed)
        assertTrue(reset.resetByEpoch)
        assertFalse(reset.resetByGeneration)
        assertEquals(0, reset.crashCount)

        // リセット直後の初回クラッシュが確実に計上されること
        val crashAfterReset = guard.evaluateAndArm(genV1, 506, t0 + 5_000L, emptyList(), remoteResetEpoch = 1L)
        assertTrue(crashAfterReset.allowed)
        assertFalse(crashAfterReset.resetByGeneration)
        assertEquals(1, crashAfterReset.crashCount)
    }

    @Test fun isolatesFilesPerProcessAndRecoversFromCorruptFile() {
        val sdhms = CrashGuard(tempFolder.root, "com.sec.android.sdhms")
        val gos = CrashGuard(tempFolder.root, "com.samsung.android.game.gos")
        val t0 = 1_700_000_000_000L

        // SDHMS をブロックしても GOS には影響しない
        sdhms.evaluateAndArm(genV1, 601, t0, emptyList())
        sdhms.evaluateAndArm(genV1, 602, t0 + 1_000L, emptyList())
        sdhms.evaluateAndArm(genV1, 603, t0 + 2_000L, emptyList())
        assertFalse(sdhms.evaluateAndArm(genV1, 604, t0 + 3_000L, emptyList()).allowed)
        assertTrue(gos.evaluateAndArm(genV1, 701, t0 + 3_000L, emptyList()).allowed)

        // 破損ファイルがあっても例外にならず安全に再初期化されること
        val corruptFile = File(tempFolder.root, "guard_corrupt_proc.properties")
        corruptFile.writeText("blocked=not_a_bool\nmodule_version=xyz\n\u0000")
        val corruptGuard = CrashGuard(tempFolder.root, "corrupt:proc")
        assertTrue(corruptGuard.evaluateAndArm(genV1, 801, t0, emptyList()).allowed)
    }
}
