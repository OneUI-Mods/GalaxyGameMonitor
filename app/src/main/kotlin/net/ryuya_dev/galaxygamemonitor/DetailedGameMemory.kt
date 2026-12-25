package net.ryuya_dev.galaxygamemonitor

import java.io.IOException
import java.util.concurrent.TimeUnit

internal object DetailedGameMemory {
    // ゲームのメインスレッドに負荷をかけないよう、adb dumpsys meminfo と同じ
    // プロセスの集計値を system_server 内で取得する。
    fun readKiB(pids: IntArray): Long? {
        require(pids.isNotEmpty() && pids.size <= MAX_PROCESSES && pids.all { it > 0 })
        val processIds = pids.distinct().joinToString(" ")
        val dump = "/system/bin/dumpsys -t 2 meminfo --local -s"
        val command = if (pids.size == 1) {
            // 単一プロセスの集計はパイプに収まるため、シェルを dumpsys に置き換える。
            "exec $dump $processIds 2>/dev/null"
        } else {
            // ゲームが複数プロセスを持つ場合は出力の合計サイズを制限する。
            """
                for pid in $processIds; do
                    $dump "${'$'}pid" 2>/dev/null |
                        /system/bin/grep -E 'MEMINFO in pid|TOTAL PSS:'
                done
            """.trimIndent()
        }
        val process = try {
            ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }

        return try {
            if (!process.waitFor(3, TimeUnit.SECONDS) || process.exitValue() != 0) return null
            process.inputStream.bufferedReader().use { parseResidentPss(it.lineSequence(), pids) }
        } catch (_: IOException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    fun parseResidentPss(lines: Sequence<String>, pids: IntArray): Long? {
        val expected = pids.toSet()
        val samples = mutableMapOf<Int, Long>()
        var pid: Int? = null
        for (line in lines) {
            val header = pidHeader.find(line)
            if (header != null) {
                pid = header.groupValues[1].toIntOrNull()?.takeIf(expected::contains)
                continue
            }

            val current = pid ?: continue
            val total = totalPss.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: continue
            // 別形式の TOTAL SWAP (KB) は既に TOTAL PSS から除外されている。
            val swap = swapPss.find(line)?.groupValues?.get(1)?.toLongOrNull()
                ?: if (swapSize.containsMatchIn(line)) 0L else continue
            if (total >= swap) samples[current] = total - swap
            pid = null
        }
        return samples.values.sum().takeIf { samples.keys == expected && it > 0L }
    }

    const val MAX_PROCESSES = 16
    private val pidHeader = Regex("^\\*\\* MEMINFO in pid (\\d+) \\[")
    private val totalPss = Regex("^\\s*TOTAL PSS:\\s+(\\d+)")
    private val swapPss = Regex("TOTAL SWAP PSS:\\s+(\\d+)")
    private val swapSize = Regex("TOTAL SWAP \\(KB\\):\\s+\\d+")
}
