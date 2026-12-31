package net.ryuya_dev.galaxygamemonitor

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** 終了済みの SDHMS / GOS プロセスが HYPER-HAL に残したタイムアウト無しの孤児ロックを安全に解放する。 */
internal object SdhmsGpuOrphanCleanup {
    enum class Status { CHECKING, CLEAN, CLEARED, ROOT_REQUIRED, FAILED }

    private const val TAG = "GalaxyGameMonitor"
    private const val SERVICE = "vendor.samsung.hardware.hyper.ISehHyPer/default"
    private const val HAL_PROCESS = "vendor.samsung.hardware.hyper-service"
    private const val ROOT_MARKER = "SDHMS_GPU_ROOT_OK"
    private const val DUMP_MARKER = "****HyPerDump****"
    private const val MAX_DUMP_BYTES = 256 * 1024
    private const val MAX_CANDIDATES = 32

    // V2 の release は PID とスロットの順に 32 ビット整数を受け取る。
    private const val RELEASE_TRANSACTION = 2
    private const val GET_INTERFACE_VERSION = 16_777_215

    private val header = Regex("""REQ TIME\s*\|\s*PID\s*\|\s*REQID\s*\|\s*TIMEOUT\s*=>\s*REQ_INFO""")
    private val border = Regex("={4,}")
    private val separator = Regex("-{4,}")

    // 月・日・時はゼロ埋めされず、空白で桁をそろえる場合がある。
    private val activeRow = Regex(
        """\d{1,2}/\d{1,2}\s+\d{1,2}:\d{2}:\d{2}\.\d{3}\s*\|\s*(\d+)\s*\|\s*(-?\d+)\s*\|""" +
            """\s*(N/A|-?\d+)\(\d+\)\s*=>\s*+([^#]*)#([^#\[\]]*)\[[^]]*]""",
    )
    private val resourcesFormat = Regex("""\[[^\[\]#]+](?:\s*\[[^\[\]#]+])*""")

    internal data class Request(val pid: Int, val id: Int, val owner: String, val resources: String)
    internal data class ActiveTable(val requests: List<Request>, val ids: Set<Int>)
    private data class Snapshot(val halPid: Int, val gosPids: Set<Int>, val table: ActiveTable)
    internal data class RootResult(val exitCode: Int, val output: String) {
        val elevated: Boolean get() = output.lineSequence().firstOrNull() == ROOT_MARKER
    }

    fun run(context: Context, sdhmsPid: Int): Status {
        if (!SdhmsGpuThermalHook.supportsDevice()) return Status.FAILED
        return runCatching {
            inspectAndRelease(sdhmsPid) { command -> root(context, command) }
        }.getOrElse {
            Log.w(TAG, "Could not check for orphaned SDHMS/GOS requests: ${it.javaClass.simpleName}")
            Status.FAILED
        }
    }

    internal fun inspectAndRelease(sdhmsPid: Int, execute: (String) -> RootResult?): Status {
        if (sdhmsPid <= 0) return Status.FAILED
        val dump = dumpCommand(sdhmsPid)
        val before = execute(dump) ?: return Status.ROOT_REQUIRED
        if (!before.elevated) return Status.ROOT_REQUIRED
        val snapshot = parseSnapshot(before) ?: return Status.FAILED
        val candidates = snapshot.table.requests.filter {
            it.pid != sdhmsPid && it.pid != snapshot.halPid && it.pid !in snapshot.gosPids
        }
        if (candidates.isEmpty()) return Status.CLEAN
        if (candidates.size > MAX_CANDIDATES) return Status.FAILED

        // 途中まで解放してから不整合に気づくことがないように、全件を先に検証する。
        val release = buildString {
            appendLine("set -e")
            appendLine(processGuard(sdhmsPid, snapshot.halPid))
            appendLine(protocolGuard(snapshot.halPid))
            for (request in candidates) {
                val slot = releaseSlot(request.pid, request.id) ?: return Status.FAILED
                val pid = request.pid
                appendLine("if [ ! -d /proc/$pid ] && ! kill -0 $pid 2>/dev/null; then")
                appendLine(processGuard(sdhmsPid, snapshot.halPid))
                // PID が別プロセスに再利用されていないことを送信直前に再確認する。
                appendLine("  [ ! -e /proc/$pid/stat ] && ! kill -0 $pid 2>/dev/null || exit 3")
                appendLine("  /system/bin/service call '$SERVICE' $RELEASE_TRANSACTION i32 $pid i32 $slot >/dev/null")
                appendLine("  echo 'RELEASED ${request.id}'")
                appendLine("fi")
            }
        }
        val result = execute(release) ?: return Status.ROOT_REQUIRED
        if (!result.elevated) return Status.ROOT_REQUIRED
        val attempted = result.output.lineSequence().mapNotNull {
            if (it.startsWith("RELEASED ")) it.removePrefix("RELEASED ").toIntOrNull() else null
        }.toSet()
        if (attempted.isEmpty()) return if (result.exitCode == 0) Status.CLEAN else Status.FAILED

        // キューの反映を一度だけ待つ。所有者や期限が変わっても、同じ ID が残れば成功としない。
        repeat(2) { pass ->
            val after = parseSnapshot(execute(dump) ?: return Status.FAILED) ?: return Status.FAILED
            if (after.halPid != snapshot.halPid || result.exitCode != 0) return Status.FAILED
            if (attempted.none { it in after.table.ids }) return Status.CLEARED
            if (pass == 0) Thread.sleep(300L)
        }
        return Status.FAILED
    }

    private fun dumpCommand(sdhmsPid: Int): String = """
        set -e
        ${processGuard(sdhmsPid)}
        hal=$(/system/bin/pidof '$HAL_PROCESS')
        [ "$(/system/bin/dumpsys --pid '$SERVICE')" = "${'$'}hal" ]
        printf 'HAL_PID %s\n' "${'$'}hal"
        printf 'GOS_PIDS %s\n' "${'$'}(/system/bin/pidof '${GpuPerformanceSettings.GOS}' 2>/dev/null || true)"
        /system/bin/dumpsys -t 4 '$SERVICE'
        [ "$(/system/bin/pidof '$HAL_PROCESS')" = "${'$'}hal" ]
    """.trimIndent()

    private fun processGuard(sdhmsPid: Int, halPid: Int? = null): String = buildString {
        appendLine("[ \"$(/system/bin/pidof '${GpuPerformanceSettings.SDHMS}')\" = '$sdhmsPid' ]")
        appendLine("[ -r /proc/$sdhmsPid/stat ]")
        if (halPid != null) {
            appendLine("[ \"$(/system/bin/pidof '$HAL_PROCESS')\" = '$halPid' ]")
            appendLine("[ \"$(/system/bin/dumpsys --pid '$SERVICE')\" = '$halPid' ]")
        }
    }

    // 実行中のサービスにマップされた V2 と要求管理ライブラリを確認してから、
    // 読み取り専用の getInterfaceVersion で例外なし・版番号 2 の応答だけを許可する。
    private fun protocolGuard(halPid: Int): String = """
        /system/bin/grep -Eq ' r-xp .* /(vendor|odm)/lib64/(hw/)?vendor\.samsung\.hardware\.hyper-V2-ndk\.so$' /proc/$halPid/maps
        /system/bin/grep -Eq ' r-xp .* /(vendor|odm)/lib64/(hw/)?(libSamsungHyper|libhyper)\.so$' /proc/$halPid/maps
        version=$(/system/bin/service call '$SERVICE' $GET_INTERFACE_VERSION)
        printf '%s\n' "${'$'}version" | /system/bin/grep -Eq "^Result: Parcel\\(00000000[[:space:]]+00000002[[:space:]]*('\\.{8}')?\\)$"
    """.trimIndent()

    private fun parseSnapshot(result: RootResult): Snapshot? {
        if (result.exitCode != 0 || !result.elevated) return null
        val parts = result.output.split(DUMP_MARKER)
        if (parts.size != 3 || parts.last().isNotBlank()) return null
        val lines = parts.first().trimEnd('\r', '\n').lines()
        if (lines.size != 3 || !lines[1].startsWith("HAL_PID ") || !lines[2].startsWith("GOS_PIDS ")) return null
        val halPid = lines[1].removePrefix("HAL_PID ").toIntOrNull()?.takeIf { it > 0 } ?: return null
        val gosPids = lines[2].removePrefix("GOS_PIDS ").split(' ').filter { it.isNotEmpty() }
            .map { it.toIntOrNull()?.takeIf { pid -> pid > 0 } ?: return null }.toSet()
        // HyPerUtil::writeDump は設定に応じて平文または 64 文字ごとに改行した Base64 を出力する。
        val payload = parts[1].trim('\r', '\n')
        val decoded = if (payload.startsWith("====")) payload else runCatching {
            val encoded = payload.replace("\n", "").replace("\r", "")
            Base64.getDecoder().decode(encoded).decodeToString(throwOnInvalidSequence = true)
        }.getOrNull() ?: return null
        return Snapshot(halPid, gosPids, parseActiveRequests(decoded) ?: return null)
    }

    internal fun parseActiveRequests(dump: String): ActiveTable? {
        // 先頭の現行要求表だけを読む。欠損や未知の行を「要求なし」と解釈しない。
        val lines = dump.lineSequence().map(String::trim).iterator()
        if (!lines.hasNext() || !border.matches(lines.next())) return null
        if (!lines.hasNext() || !header.matches(lines.next())) return null
        if (!lines.hasNext() || !separator.matches(lines.next())) return null
        val requests = mutableListOf<Request>()
        val ids = mutableSetOf<Int>()
        for (line in lines) {
            if (border.matches(line)) return ActiveTable(requests, ids)
            val match = activeRow.matchEntire(line) ?: return null
            val (pidText, idText, timeout, info, owner) = match.destructured
            val pid = pidText.toIntOrNull() ?: return null
            val id = idText.toIntOrNull() ?: return null
            if (!ids.add(id)) return null
            if (timeout != "N/A") continue
            if (owner != GpuPerformanceSettings.SDHMS && owner != GpuPerformanceSettings.GOS) continue
            val resources = info.trim()
            if (pid <= 0 || id <= 0 || !resourcesFormat.matches(resources)) return null
            requests += Request(pid, id, owner, resources)
        }
        return null
    }

    internal fun releaseSlot(pid: Int, id: Int): Int? {
        if (pid <= 0 || id <= 0) return null
        // 負のスロットは PID 単位の一括解放になる。個別解放の式を逆算し、
        // HAL の符号付き 32 ビット乗算であふれず、元の ID に戻る場合だけ許可する。
        val sum = ((sqrt(8.0 * id + 1.0) - 1.0) / 2.0).toInt()
        val slot = sum - pid
        val product = sum.toLong() * (sum + 1)
        return slot.takeIf { it >= 0 && product <= Int.MAX_VALUE && product / 2 + it == id.toLong() }
    }

    private fun root(context: Context, command: String): RootResult? {
        val output = File.createTempFile("sdhms-gpu", ".txt", DirectBootStorage.deviceProtectedContext(context).cacheDir)
        try {
            val process = try {
                ProcessBuilder("su", "-c", "[ \"$(/system/bin/id -u)\" = 0 ] || exit 1\n" +
                    "echo '$ROOT_MARKER'\n$command")
                    .redirectErrorStream(true).redirectOutput(output).start()
            } catch (_: IOException) {
                return null
            }
            try {
                val exited = process.waitFor(8, TimeUnit.SECONDS)
                if (!exited) {
                    process.destroyForcibly()
                    process.waitFor(1, TimeUnit.SECONDS)
                }
                val contents = output.inputStream().use { it.readNBytes(MAX_DUMP_BYTES + 1) }
                check(contents.size <= MAX_DUMP_BYTES)
                return RootResult(if (exited) process.exitValue() else -1, contents.decodeToString(throwOnInvalidSequence = true))
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } finally {
            output.delete()
        }
    }
}
