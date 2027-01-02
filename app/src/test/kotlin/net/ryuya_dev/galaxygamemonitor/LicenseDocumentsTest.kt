package net.ryuya_dev.galaxygamemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class LicenseDocumentsTest {
    private val licenses = File("src/main/assets/licenses")
    private val documents = LicenseDocuments.catalog("Galaxy Game Monitor", "第三者ライブラリの通知")

    @Test fun catalogLinksToExistingLicenseAndNoticeFiles() {
        val expected = mapOf(
            "project" to "GalaxyGameMonitor.txt",
            "androidx" to "Apache-2.0.txt",
            "com.google.android.material:material" to "Apache-2.0.txt",
            "org.jetbrains.kotlin" to "KOTLIN-2.5.0.txt",
            "org.luckypray:dexkit" to "DEXKIT-2.3.1.txt",
            "dev.rikka.ndk.thirdparty:cxx" to "LIBCXX-1.2.0.txt",
            "com.google.flatbuffers:flatbuffers-java" to "Apache-2.0.txt",
            "dev.ryuya.xposedkit:xposed-runtime-kit" to "GalaxyGameMonitor.txt",
            "io.github.libxposed:service" to "Apache-2.0.txt",
            "notices" to "NOTICE.txt",
        )
        for ((id, name) in expected) {
            val document = documents.single { it.id == id }
            assertEquals(id, "licenses/$name", document.asset)
            if (id != "project" && id != "notices") {
                assertEquals(id, "licenses/NOTICE.txt", document.notice)
            }
        }
        val files = licenses.listFiles().orEmpty().filter { it.isFile && it.length() > 0 }
        for (name in expected.values.toSet()) {
            assertTrue(name, files.any { it.name == name })
        }
    }

    @Test fun noticeIdentifiesVersionedLibrariesAndCompileOnlyApi() {
        val notice = licenses.resolve("NOTICE.txt").readText()
        for (document in documents.filter { it.version.isNotEmpty() && it.notice.isNotEmpty() }) {
            assertTrue(document.id, notice.contains(document.id))
            assertTrue(document.version, notice.contains(document.version))
        }
        assertTrue(notice.contains("libxposed API 102.0.0"))
    }

    @Test fun dexKitIncludesCompleteLgplV3AndGplV3() {
        val file = licenses.resolve("DEXKIT-2.3.1.txt")
        val lines = file.readLines().map { it.trim() }
        for (title in listOf("GNU LESSER GENERAL PUBLIC LICENSE", "GNU GENERAL PUBLIC LICENSE")) {
            val index = lines.indexOf(title)
            assertTrue(title, index >= 0)
            assertEquals(title, "Version 3, 29 June 2007", lines[index + 1])
        }
        // 見出しだけが残る欠落も検出するため、AppBatteryTools の原本全体と照合する。
        assertSha256(file, "41d5f455fd3514b0f0ff15412a8b3252821d59981cc797a23ff817958b16bde3")
    }

    @Test fun transitiveLicenseTextsMatchOriginals() {
        assertSha256(
            licenses.resolve("LIBCXX-1.2.0.txt"),
            "539dd7aed86e8a4f12cbdd0e6c50c189c7d74847e4fecc64ce2c6ee3a01da38b",
        )
        assertSha256(
            licenses.resolve("KOTLIN-2.5.0.txt"),
            "a6927dcb7f5e8fc82bae9c40a30d5b273b11ab1ea1c57281d99c83ce1c4c7c89",
        )
    }

    private fun assertSha256(file: File, expected: String) {
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        assertEquals(file.name, expected, digest.toHexString())
    }
}
