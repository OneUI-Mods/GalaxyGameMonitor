package net.ryuya_dev.galaxygamemonitor

import dev.ryuya.xposedkit.HotReloadGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** 機能別 DexKit キャッシュのキー生成・剪定・エンコード・LazyResource を検証する単体テスト。 */
class DexFeatureCacheTest {
    private fun baseGeneration() = DexFeatureCache.HostGeneration(
        schemaVersion = DexFeatureCache.SCHEMA_VERSION,
        moduleVersion = 51,
        buildFingerprint = "samsung/e3q/e3q:17/BP3A/1:user/release-keys",
        sdkInt = 37,
        hostVersionCode = 123456L,
        hostLastUpdateTime = 1_700_000_000_000L,
        apks = listOf(
            DexFeatureCache.ApkEntry("/system/priv-app/SDHMS/SDHMS.apk", 12345L, 1000L),
            DexFeatureCache.ApkEntry("/system/priv-app/SDHMS/split_config.arm64_v8a.apk", 4567L, 1000L),
        ),
    )

    @Test fun retiredWorkerCannotPublishEvenForTheSameVersion() {
        val gate = HotReloadGate().apply { track() }
        val generation = baseGeneration().copy(moduleVersion = BuildConfig.VERSION_CODE)
        val currentKey = DexFeatureCache.buildKey("gb_settings", generation)
        val previousKey = DexFeatureCache.buildKey("gb_settings", generation.copy(moduleVersion = BuildConfig.VERSION_CODE - 1))
        val writes = mutableListOf<String>()
        DexFeatureCache.publishIfCurrent(gate, previousKey) { writes.add("old") }
        DexFeatureCache.publishIfCurrent(gate, currentKey) { writes.add("current") }
        assertTrue(gate.tryRetire {})
        DexFeatureCache.publishIfCurrent(gate, currentKey) { writes.add("late") }
        assertEquals(listOf("current"), writes)
    }

    @Test fun rejectsOldOrMalformedKeysBeforeEvictingCurrentCache() {
        val key = DexFeatureCache.buildKey("gb_settings", baseGeneration())
        assertTrue(DexFeatureCache.acceptsWrite(key, 51))
        assertFalse(DexFeatureCache.acceptsWrite(key, 52))
        assertFalse(DexFeatureCache.acceptsWrite("$key|m52", 52))
        assertFalse(DexFeatureCache.acceptsWrite(key.replace("|s${DexFeatureCache.SCHEMA_VERSION}|", "|s0|"), 51))
        assertFalse(DexFeatureCache.acceptsWrite("gb_settings|invalid", 51))
    }

    @Test fun buildsDistinctKeysForAllGenerationFields() {
        val base = baseGeneration()
        val keyBase = DexFeatureCache.buildKey("sdhms_gpu", base)

        assertNotEquals(keyBase, DexFeatureCache.buildKey("sdhms_cpu", base))
        assertNotEquals(keyBase, DexFeatureCache.buildKey("sdhms_gpu", base.copy(schemaVersion = 99)))
        assertNotEquals(keyBase, DexFeatureCache.buildKey("sdhms_gpu", base.copy(moduleVersion = 52)))
        assertNotEquals(keyBase, DexFeatureCache.buildKey("sdhms_gpu", base.copy(buildFingerprint = "other/fp")))
        assertNotEquals(keyBase, DexFeatureCache.buildKey("sdhms_gpu", base.copy(sdkInt = 36)))
        assertNotEquals(keyBase, DexFeatureCache.buildKey("sdhms_gpu", base.copy(hostVersionCode = 123457L)))
        assertNotEquals(keyBase, DexFeatureCache.buildKey("sdhms_gpu", base.copy(hostLastUpdateTime = 1_700_000_009_000L)))
        assertNotEquals(
            keyBase,
            DexFeatureCache.buildKey(
                "sdhms_gpu",
                base.copy(
                    apks = listOf(
                        base.apks[0],
                        base.apks[1].copy(length = 9999L),
                    ),
                ),
            ),
        )
    }

    @Test fun roundTripsEncodedBindingsWithAndWithoutTimestamp() {
        val original = linkedMapOf(
            "limitType" to "j5.e2",
            "applyMethod" to "k",
            "applyParams" to "int,boolean",
        )
        val encoded = DexFeatureCache.encode("ready", original, updatedAtMs = 1_700_000_123_456L)
        val decoded = DexFeatureCache.decodeWithTimestamp(encoded)
        assertEquals(DexFeatureCache.CachedEntry("ready", original, 1_700_000_123_456L), decoded)
        assertEquals("ready" to original, DexFeatureCache.decodeRaw(encoded))

        // 旧形式（タイムスタンプなし）の後方互換デコード
        val legacyEncoded = DexFeatureCache.encode("ready", original, updatedAtMs = 0L)
        assertEquals(DexFeatureCache.CachedEntry("ready", original, 0L), DexFeatureCache.decodeWithTimestamp(legacyEncoded))
        assertNull(DexFeatureCache.decodeRaw("corrupted"))
    }

    @Test fun evictsOnlyOldestEntriesWhenLimitExceededInsteadOfClearingAll() {
        val existing = LinkedHashMap<String, String>()
        // 機能 A の旧世代（必ず削除されるべき）
        existing["feat_a|old_gen"] = DexFeatureCache.encode("ready", mapOf("k" to "v"), updatedAtMs = 9999L)
        // 別機能のエントリを 5 件（時刻 100, 200, 300, 400, 500）
        existing["feat_b|1"] = DexFeatureCache.encode("ready", mapOf("k" to "1"), updatedAtMs = 100L)
        existing["feat_c|1"] = DexFeatureCache.encode("ready", mapOf("k" to "2"), updatedAtMs = 200L)
        existing["feat_d|1"] = DexFeatureCache.encode("ready", mapOf("k" to "3"), updatedAtMs = 300L)
        existing["feat_e|1"] = DexFeatureCache.encode("ready", mapOf("k" to "4"), updatedAtMs = 400L)
        existing["feat_f|1"] = DexFeatureCache.encode("ready", mapOf("k" to "5"), updatedAtMs = 500L)

        // 上限 4 件に新規 "feat_a|new_gen" を追加すると、既存から "feat_a|old_gen" と最も古い 2 件 (feat_b, feat_c) のみ削除される
        val evicted = DexFeatureCache.selectEvictionKeys(existing, "feat_a|new_gen", maxEntries = 4)
        assertTrue("feat_a|old_gen" in evicted)
        assertTrue("feat_b|1" in evicted)
        assertTrue("feat_c|1" in evicted)
        assertFalse("feat_d|1" in evicted)
        assertFalse("feat_e|1" in evicted)
        assertFalse("feat_f|1" in evicted)
        assertEquals(3, evicted.size)
    }

    @Test fun lazyResourceSharesSingleInstanceAndClosesOnConfigureFailure() {
        val createCount = AtomicInteger(0)
        val closeCount = AtomicInteger(0)
        val configuredCount = AtomicInteger(0)

        class FakeBridge : AutoCloseable {
            override fun close() {
                closeCount.incrementAndGet()
            }
        }

        val holder = DexFeatureCache.LazyResource(
            factory = {
                createCount.incrementAndGet()
                FakeBridge()
            },
            configure = {
                configuredCount.incrementAndGet()
            },
        )
        holder.use { lazy ->
            val first = lazy.obtain()
            val second = lazy.obtain()
            assertSame(first, second)
        }
        assertEquals(1, createCount.get())
        assertEquals(1, configuredCount.get())
        assertEquals(1, closeCount.get())

        // configure 時に例外が発生した場合も必ず close() されること
        val failCloseCount = AtomicInteger(0)
        val failingHolder = DexFeatureCache.LazyResource(
            factory = {
                AutoCloseable { failCloseCount.incrementAndGet() }
            },
            configure = {
                throw IllegalStateException("setThreadNum failed")
            },
        )
        var threw = false
        try {
            failingHolder.use { it.obtain() }
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(1, failCloseCount.get())
    }
}
