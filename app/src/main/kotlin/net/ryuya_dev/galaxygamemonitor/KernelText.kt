package net.ryuya_dev.galaxygamemonitor

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.SequenceInputStream

// sysfs の単一値は通常数バイトだが、長いレコードも末尾まで読む。
internal fun File.readKernelText(bufferSize: Int = 128): String? = try {
    inputStream().use { input ->
        val prefix = ByteArray(bufferSize)
        val length = input.readNBytes(prefix, 0, prefix.size)
        if (length < prefix.size) prefix.decodeToString(0, length)
        else SequenceInputStream(ByteArrayInputStream(prefix), input).reader().use { it.readText() }
    }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}
