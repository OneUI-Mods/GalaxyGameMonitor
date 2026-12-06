package net.ryuya_dev.galaxygamemonitor

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 機能ごとに独立した DexKit 解析結果を永続キャッシュするヘルパー。
 * APK パス・更新時刻・サイズ・モジュール versionCode の組み合わせを世代キーとし、
 * キャッシュヒット時は libdexkit.so をロードせず即座に解決結果を返す。
 */
internal object DexFeatureCache {
    private const val TAG = "GalaxyGameMonitor"
    const val METHOD_READ = "dexkit_cache_read"
    const val METHOD_WRITE = "dexkit_cache_write"
    const val KEY_CACHE_KEY = "dexkit_cache_key"
    const val KEY_HIT = "dexkit_hit"
    const val KEY_STATE = "dexkit_state"
    const val KEY_KEYS = "dexkit_keys"
    const val KEY_VALUES = "dexkit_values"
    private const val STATE_READY = "ready"
    private const val STATE_MISSING = "missing"
    private const val PREFS_NAME = "dexkit_feature_cache"
    private const val MAX_STORED_ENTRIES = 64

    private data class CachedEntry(val state: String, val bindings: Map<String, String>)

    // 同一プロセス内のホットリロードでも IPC 往復を省くメモリキャッシュ
    private val memory = ConcurrentHashMap<String, CachedEntry>()
    @Volatile private var moduleInfo: ApplicationInfo? = null
    @Volatile private var nativeLoaded = false

    /** モジュール自身の APK 情報を登録し、フック先プロセス内でも libdexkit.so を確実にロードできるようにする。 */
    fun configureModule(info: ApplicationInfo) {
        moduleInfo = info
    }

    @Synchronized
    private fun loadNative() {
        if (nativeLoaded) return
        val info = moduleInfo
        if (info == null) {
            System.loadLibrary("dexkit")
        } else {
            val extracted = File(info.nativeLibraryDir, "libdexkit.so")
            if (extracted.isFile) {
                System.load(extracted.absolutePath)
            } else {
                val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
                val entry = ZipFile(info.sourceDir).use { zip ->
                    abis.map { "lib/$it/libdexkit.so" }.firstOrNull { name ->
                        zip.getEntry(name)?.method == ZipEntry.STORED
                    }
                }
                if (entry != null) {
                    System.load("${info.sourceDir}!/$entry")
                } else {
                    System.loadLibrary("dexkit")
                }
            }
        }
        nativeLoaded = true
    }

    /** 対象 APK と機能名からキャッシュ世代キーを生成する。 */
    internal fun buildKey(feature: String, apkPath: String, lastModified: Long, length: Long, moduleVersion: Int): String =
        "$feature|$moduleVersion|$length|$lastModified|$apkPath"

    /** 機能単位で DexKit 解析を実行（またはキャッシュから復元）する。失敗時は null を返す。 */
    fun resolve(
        context: Context?,
        apkPath: String?,
        feature: String,
        scan: (DexKitBridge) -> Map<String, String>?,
    ): Map<String, String>? {
        val apk = apkPath?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isFile && it.canRead() }
            ?: return null
        val key = buildKey(feature, apk.path, apk.lastModified(), apk.length(), BuildConfig.VERSION_CODE)

        memory[key]?.let { cached ->
            return cached.bindings.takeIf { cached.state == STATE_READY }
        }

        // Provider の永続キャッシュを確認（ヒット時は DexKit を一切起動しない）
        val persisted = context?.let { readRemote(it, key) }
        if (persisted != null) {
            memory[key] = persisted
            return persisted.bindings.takeIf { persisted.state == STATE_READY }
        }

        val entry = runCatching {
            loadNative()
            DexKitBridge.create(apk.path).use { bridge ->
                bridge.setThreadNum(2)
                val found = scan(bridge)
                if (found != null && found.isNotEmpty()) {
                    Log.i(TAG, "DexKit resolved feature '$feature' (${found.size} bindings)")
                    CachedEntry(STATE_READY, found)
                } else {
                    Log.w(TAG, "DexKit could not match feature '$feature' in ${apk.name}")
                    CachedEntry(STATE_MISSING, emptyMap())
                }
            }
        }.onFailure { error ->
            Log.w(TAG, "DexKit scan failed for feature '$feature': ${error.javaClass.simpleName}: ${error.message}")
        }.getOrNull() ?: return null

        memory[key] = entry
        context?.let { writeRemote(it, key, entry) }
        return entry.bindings.takeIf { entry.state == STATE_READY }
    }

    private fun readRemote(context: Context, key: String): CachedEntry? {
        val reply = runCatching {
            DisplaySettings.callRemote(
                context.contentResolver,
                METHOD_READ,
                Bundle().apply { putString(KEY_CACHE_KEY, key) },
            )
        }.getOrNull() ?: return null
        if (!reply.getBoolean(KEY_HIT, false)) return null
        val state = reply.getString(KEY_STATE) ?: return null
        val keys = reply.getStringArrayList(KEY_KEYS).orEmpty()
        val values = reply.getStringArrayList(KEY_VALUES).orEmpty()
        if (keys.size != values.size) return null
        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) {
            map[keys[i]] = values[i]
        }
        return CachedEntry(state, map)
    }

    private fun writeRemote(context: Context, key: String, entry: CachedEntry) {
        runCatching {
            val keys = ArrayList<String>(entry.bindings.size)
            val values = ArrayList<String>(entry.bindings.size)
            for ((k, v) in entry.bindings) {
                keys.add(k)
                values.add(v)
            }
            DisplaySettings.callRemote(
                context.contentResolver,
                METHOD_WRITE,
                Bundle().apply {
                    putString(KEY_CACHE_KEY, key)
                    putString(KEY_STATE, entry.state)
                    putStringArrayList(KEY_KEYS, keys)
                    putStringArrayList(KEY_VALUES, values)
                },
            )
        }
    }

    /** Provider 側：永続キャッシュを読み出す。 */
    @Synchronized
    fun readFromStore(context: Context, key: String): Bundle {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(key, null) ?: return Bundle().apply { putBoolean(KEY_HIT, false) }
        val decoded = decode(raw) ?: return Bundle().apply { putBoolean(KEY_HIT, false) }
        val keys = ArrayList<String>(decoded.bindings.size)
        val values = ArrayList<String>(decoded.bindings.size)
        for ((k, v) in decoded.bindings) {
            keys.add(k)
            values.add(v)
        }
        return Bundle().apply {
            putBoolean(KEY_HIT, true)
            putString(KEY_STATE, decoded.state)
            putStringArrayList(KEY_KEYS, keys)
            putStringArrayList(KEY_VALUES, values)
        }
    }

    /** Provider 側：永続キャッシュへ保存する（古い世代が増えすぎないよう上限管理）。 */
    @Synchronized
    fun writeToStore(context: Context, key: String, state: String, keys: List<String>, values: List<String>) {
        if (keys.size != values.size) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        val featurePrefix = key.substringBefore('|') + "|"
        // 同一機能の古い世代エントリを掃除する
        for (existing in prefs.all.keys) {
            if (existing != key && existing.startsWith(featurePrefix)) {
                edit.remove(existing)
            }
        }
        if (prefs.all.size >= MAX_STORED_ENTRIES) {
            edit.clear()
        }
        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) {
            map[keys[i]] = values[i]
        }
        edit.putString(key, encode(CachedEntry(state, map))).apply()
    }

    internal fun encode(state: String, bindings: Map<String, String>): String =
        encode(CachedEntry(state, bindings))

    internal fun decodeRaw(raw: String): Pair<String, Map<String, String>>? =
        decode(raw)?.let { it.state to it.bindings }

    private fun encode(entry: CachedEntry): String = buildString {
        append(entry.state)
        for ((k, v) in entry.bindings) {
            append('\n').append(k).append('=').append(v)
        }
    }

    private fun decode(raw: String): CachedEntry? {
        val lines = raw.split('\n')
        val state = lines.firstOrNull()?.takeIf { it == STATE_READY || it == STATE_MISSING } ?: return null
        val bindings = LinkedHashMap<String, String>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            bindings[line.substring(0, sep)] = line.substring(sep + 1)
        }
        return CachedEntry(state, bindings)
    }
}
