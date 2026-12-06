package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 機能別 DexKit キャッシュのキー生成とエンコード・デコードを検証する単体テスト。 */
class DexFeatureCacheTest {
    @Test fun buildsDistinctKeysPerFeatureAndApkGeneration() {
        val gpuKey = DexFeatureCache.buildKey("sdhms_gpu", "/system/priv-app/SDHMS.apk", 1000L, 12345L, 51)
        val cpuKey = DexFeatureCache.buildKey("sdhms_cpu", "/system/priv-app/SDHMS.apk", 1000L, 12345L, 51)
        val updatedApkKey = DexFeatureCache.buildKey("sdhms_gpu", "/system/priv-app/SDHMS.apk", 2000L, 12345L, 51)
        assertEquals(true, gpuKey != cpuKey)
        assertEquals(true, gpuKey != updatedApkKey)
    }

    @Test fun roundTripsEncodedBindingsSafely() {
        val original = linkedMapOf(
            "limitType" to "j5.e2",
            "applyMethod" to "k",
            "applyParams" to "int,boolean",
        )
        val encoded = DexFeatureCache.encode("ready", original)
        val decoded = DexFeatureCache.decodeRaw(encoded)
        assertEquals("ready" to original, decoded)
        assertNull(DexFeatureCache.decodeRaw("corrupted"))
    }
}
