package net.ryuya_dev.galaxygamemonitor

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import dev.ryuya.xposedkit.HotReloadGate
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 機能ごとに独立した DexKit 解析結果を DE ストレージへ永続キャッシュするヘルパー。
 * schemaVersion・Build.FINGERPRINT・SDK_INT・ホスト versionCode/lastUpdateTime・全 APK メタデータ・
 * モジュール versionCode を世代キーに含め、キャッシュヒット時は libdexkit.so をロードせず即座に復元する。
 * また、バッチ IPC 読み出しと LazyBridge による 1 回の DexKitBridge 共有スキャンを提供する。
 */
internal object DexFeatureCache {
    private const val TAG = "GalaxyGameMonitor"
    internal const val SCHEMA_VERSION = 2

    const val METHOD_READ = "dexkit_cache_read"
    const val METHOD_READ_BATCH = "dexkit_cache_read_batch"
    const val METHOD_WRITE = "dexkit_cache_write"
    const val KEY_CACHE_KEY = "dexkit_cache_key"
    const val KEY_CACHE_KEYS = "dexkit_cache_keys"
    const val KEY_BATCH_RESULTS = "dexkit_batch_results"
    const val KEY_HIT = "dexkit_hit"
    const val KEY_STATE = "dexkit_state"
    const val KEY_KEYS = "dexkit_keys"
    const val KEY_VALUES = "dexkit_values"

    internal const val STATE_READY = "ready"
    internal const val STATE_MISSING = "missing"
    private const val PREFS_NAME = "dexkit_feature_cache"
    internal const val MAX_STORED_ENTRIES = 64

    /** 個別 APK ファイルの世代識別情報。 */
    internal data class ApkEntry(
        val path: String,
        val length: Long,
        val lastModified: Long,
    )

    /** キャッシュ世代キーを構成するホスト・OS・モジュール情報。 */
    internal data class HostGeneration(
        val schemaVersion: Int,
        val moduleVersion: Int,
        val buildFingerprint: String,
        val sdkInt: Int,
        val hostVersionCode: Long,
        val hostLastUpdateTime: Long,
        val apks: List<ApkEntry>,
    )

    internal data class CachedEntry(
        val state: String,
        val bindings: Map<String, String>,
        val updatedAtMs: Long = 0L,
    )

    /** バッチキャッシュ参照の結果。 */
    internal data class BatchLookup(
        val primaryApkPath: String,
        val generation: HostGeneration,
        val featureKeys: Map<String, String>,
        val cached: Map<String, CachedEntry>,
        val uncachedFeatures: List<String>,
    ) {
        /** すべての対象機能がキャッシュ済みであれば true。 */
        val allCached: Boolean get() = uncachedFeatures.isEmpty()

        /** 指定機能の READY 束縛を返す（未一致またはキャッシュミス時は null）。 */
        fun readyBindings(feature: String): Map<String, String>? =
            cached[feature]?.takeIf { it.state == STATE_READY }?.bindings
    }

    /**
     * 共有リソースを遅延生成し、構成例外時も含めて確実にクローズする汎用ホルダー。
     */
    internal open class LazyResource<T : AutoCloseable>(
        private val factory: () -> T,
        private val configure: (T) -> Unit,
    ) : AutoCloseable {
        private var resource: T? = null
        private var closed = false

        @Synchronized
        fun obtain(): T {
            check(!closed) { "LazyResource is already closed" }
            resource?.let { return it }
            val created = factory()
            try {
                configure(created)
            } catch (error: Throwable) {
                runCatching { created.close() }
                throw error
            }
            resource = created
            return created
        }

        @Synchronized
        override fun close() {
            closed = true
            val current = resource
            resource = null
            if (current != null) {
                runCatching { current.close() }
            }
        }
    }

    /**
     * 複数機能のスキャンで 1 つの DexKitBridge インスタンスを遅延生成・共有するラッパー。
     * スレッド数を 2 に制限し、生成途中や setThreadNum 失敗時も含めて必ずネイティブハンドルを解放する。
     */
    internal class LazyBridge(
        apkPath: String,
    ) : LazyResource<DexKitBridge>(
        factory = {
            loadNative()
            DexKitBridge.create(apkPath)
        },
        configure = { bridge ->
            bridge.setThreadNum(DEXKIT_THREADS)
        },
    )

    private const val DEXKIT_THREADS = 2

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

    /** ホスト情報と機能名からキャッシュ世代キーを生成する。 */
    internal fun buildKey(feature: String, generation: HostGeneration): String {
        val apkSummary = generation.apks.joinToString(";") { entry ->
            "${entry.path}:${entry.length}:${entry.lastModified}"
        }
        return "$feature|s${generation.schemaVersion}|m${generation.moduleVersion}" +
            "|sdk${generation.sdkInt}|fp=${generation.buildFingerprint}" +
            "|hv=${generation.hostVersionCode}|ut=${generation.hostLastUpdateTime}" +
            "|apks=$apkSummary"
    }

    /** ホストの APK 群・バージョン・OS フィンガープリントを収集する。 */
    internal fun captureGeneration(context: Context?, apkPath: String?): Pair<String, HostGeneration>? {
        val appInfo = context?.applicationInfo
        val primaryPath = apkPath?.takeIf { it.isNotEmpty() } ?: appInfo?.sourceDir?.takeIf { it.isNotEmpty() }
            ?: return null
        val primaryFile = File(primaryPath)
        if (!primaryFile.isFile || !primaryFile.canRead()) return null

        val allPaths = LinkedHashSet<String>()
        allPaths.add(primaryFile.path)
        appInfo?.sourceDir?.takeIf { it.isNotEmpty() }?.let { allPaths.add(it) }
        appInfo?.splitSourceDirs?.sorted()?.forEach { split ->
            if (split.isNotEmpty()) allPaths.add(split)
        }

        val apkEntries = allPaths.mapNotNull { path ->
            val file = File(path)
            if (file.isFile) ApkEntry(file.path, file.length(), file.lastModified()) else null
        }
        if (apkEntries.isEmpty()) return null

        val pkgInfo = context?.let { ctx ->
            runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        }
        val generation = HostGeneration(
            schemaVersion = SCHEMA_VERSION,
            moduleVersion = BuildConfig.VERSION_CODE,
            buildFingerprint = Build.FINGERPRINT.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            hostVersionCode = pkgInfo?.longVersionCode ?: 0L,
            hostLastUpdateTime = pkgInfo?.lastUpdateTime ?: 0L,
            apks = apkEntries,
        )
        return primaryFile.path to generation
    }

    /**
     * 複数機能のキャッシュ状態のみを 1 回の IPC バッチ読み出しで確認する（DexKit は一切起動しない）。
     * メインスレッドでキャッシュヒット判定を行うために使用する。
     */
    fun peekCachedBatch(
        context: Context?,
        apkPath: String?,
        features: List<String>,
    ): BatchLookup? {
        val (primaryPath, generation) = captureGeneration(context, apkPath) ?: return null
        val featureKeys = LinkedHashMap<String, String>(features.size)
        val resolved = LinkedHashMap<String, CachedEntry>()
        val missingForIpc = ArrayList<String>()

        for (feature in features) {
            val key = buildKey(feature, generation)
            featureKeys[feature] = key
            val mem = memory[key]
            if (mem != null) {
                resolved[feature] = mem
            } else {
                missingForIpc.add(key)
            }
        }

        if (missingForIpc.isNotEmpty() && context != null) {
            val remote = readBatchRemote(context, missingForIpc)
            for (feature in features) {
                if (feature in resolved) continue
                val key = featureKeys.getValue(feature)
                val entry = remote[key]
                if (entry != null) {
                    memory[key] = entry
                    resolved[feature] = entry
                }
            }
        }

        val uncached = features.filter { it !in resolved }
        return BatchLookup(primaryPath, generation, featureKeys, resolved, uncached)
    }

    /**
     * 未キャッシュ機能のみを 1 回の LazyBridge 共有スキャンで解決し、結果を永続キャッシュへ保存する。
     * 一時例外（LinkageError / OutOfMemoryError / RuntimeException 等）では負キャッシュを永続化しない。
     */
    fun resolveMissingWithSharedBridge(
        context: Context?,
        lookup: BatchLookup,
        scanners: Map<String, (DexKitBridge) -> Map<String, String>?>,
        gate: HotReloadGate,
    ): Map<String, Map<String, String>?> {
        val output = LinkedHashMap<String, Map<String, String>?>()
        for ((feature, entry) in lookup.cached) {
            output[feature] = entry.bindings.takeIf { entry.state == STATE_READY }
        }
        if (lookup.uncachedFeatures.isEmpty()) return output

        val now = System.currentTimeMillis()
        LazyBridge(lookup.primaryApkPath).use { lazy ->
            for (feature in lookup.uncachedFeatures) {
                if (gate.isRetired) break
                val scanner = scanners[feature] ?: continue
                val key = lookup.featureKeys.getValue(feature)
                val entry = try {
                    val bridge = lazy.obtain()
                    val found = scanner(bridge)
                    if (found != null && found.isNotEmpty()) {
                        Log.i(TAG, "DexKit resolved feature '$feature' (${found.size} bindings)")
                        CachedEntry(STATE_READY, found, now)
                    } else {
                        Log.w(TAG, "DexKit could not match feature '$feature' in ${File(lookup.primaryApkPath).name}")
                        CachedEntry(STATE_MISSING, emptyMap(), now)
                    }
                } catch (error: Throwable) {
                    // ネイティブロード失敗や OOM 等の一時例外は負キャッシュとして永続化しない
                    Log.w(TAG, "DexKit scan failed for feature '$feature': ${error.javaClass.simpleName}: ${error.message}")
                    if (error is VirtualMachineError && error !is OutOfMemoryError) throw error
                    null
                }
                if (entry != null) {
                    // 解析そのものは退避を妨げず、書き込みだけを世代の読み取りロックで囲む。
                    publishIfCurrent(gate, key) {
                        memory[key] = entry
                        if (context != null) writeRemote(context, key, entry)
                    }
                    output[feature] = entry.bindings.takeIf { entry.state == STATE_READY }
                } else {
                    output[feature] = null
                }
            }
        }
        return output
    }

    /** 複数機能をバッチキャッシュ参照＋共有 LazyBridge で一括解決する。 */
    fun resolveBatch(
        context: Context?,
        apkPath: String?,
        scanners: Map<String, (DexKitBridge) -> Map<String, String>?>,
        gate: HotReloadGate,
    ): Map<String, Map<String, String>?> {
        val lookup = peekCachedBatch(context, apkPath, scanners.keys.toList()) ?: return emptyMap()
        return resolveMissingWithSharedBridge(context, lookup, scanners, gate)
    }

    internal inline fun publishIfCurrent(gate: HotReloadGate, key: String, write: () -> Unit) {
        gate.runOrBypass({}) {
            if (acceptsWrite(key)) write()
        }
    }

    /** 旧版のワーカーからの書き込みは、既存キャッシュの剪定前に拒否する。 */
    internal fun acceptsWrite(key: String, moduleVersion: Int = BuildConfig.VERSION_CODE): Boolean {
        val parts = key.split('|', limit = 4)
        return parts.size == 4 && parts[0].isNotEmpty() &&
            parts[1] == "s$SCHEMA_VERSION" && parts[2] == "m$moduleVersion"
    }

    private fun readBatchRemote(context: Context, keys: List<String>): Map<String, CachedEntry> {
        val reply = runCatching {
            DisplaySettings.callRemote(
                context.contentResolver,
                METHOD_READ_BATCH,
                Bundle().apply { putStringArrayList(KEY_CACHE_KEYS, ArrayList(keys)) },
            )
        }.getOrNull() ?: return emptyMap()

        val results = reply.getBundle(KEY_BATCH_RESULTS) ?: return emptyMap()
        val entries = LinkedHashMap<String, CachedEntry>(keys.size)
        for (key in keys) {
            val item = results.getBundle(key) ?: continue
            parseRemoteBundle(item)?.let { entries[key] = it }
        }
        return entries
    }

    private fun parseRemoteBundle(reply: Bundle): CachedEntry? {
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

    /** Provider 側：DE ストレージから単一キーの永続キャッシュを読み出す。 */
    @Synchronized
    fun readFromStore(context: Context, key: String): Bundle {
        val prefs = DirectBootStorage.sharedPreferences(context, PREFS_NAME)
        val raw = prefs.getString(key, null) ?: return Bundle().apply { putBoolean(KEY_HIT, false) }
        val decoded = decode(raw) ?: return Bundle().apply { putBoolean(KEY_HIT, false) }
        return toEntryBundle(decoded)
    }

    /** Provider 側：DE ストレージから複数キーの永続キャッシュを一括で読み出す。 */
    @Synchronized
    fun readBatchFromStore(context: Context, keys: List<String>): Bundle {
        val prefs = DirectBootStorage.sharedPreferences(context, PREFS_NAME)
        val results = Bundle()
        for (key in keys) {
            val raw = prefs.getString(key, null) ?: continue
            val decoded = decode(raw) ?: continue
            results.putBundle(key, toEntryBundle(decoded))
        }
        return Bundle().apply { putBundle(KEY_BATCH_RESULTS, results) }
    }

    private fun toEntryBundle(entry: CachedEntry): Bundle {
        val keys = ArrayList<String>(entry.bindings.size)
        val values = ArrayList<String>(entry.bindings.size)
        for ((k, v) in entry.bindings) {
            keys.add(k)
            values.add(v)
        }
        return Bundle().apply {
            putBoolean(KEY_HIT, true)
            putString(KEY_STATE, entry.state)
            putStringArrayList(KEY_KEYS, keys)
            putStringArrayList(KEY_VALUES, values)
        }
    }

    /**
     * Provider 側：DE ストレージへ永続キャッシュを同期保存する（commit 使用）。
     * 上限超過時は全消去せず、更新時刻が古いエントリのみを削除する。
     */
    @Synchronized
    fun writeToStore(
        context: Context,
        key: String,
        state: String,
        keys: List<String>,
        values: List<String>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!acceptsWrite(key) || keys.size != values.size) return
        val prefs = DirectBootStorage.sharedPreferences(context, PREFS_NAME)
        val existingEntries = LinkedHashMap<String, String>()
        for ((existingKey, rawValue) in prefs.all) {
            if (rawValue is String) existingEntries[existingKey] = rawValue
        }

        val toRemove = selectEvictionKeys(existingEntries, key, MAX_STORED_ENTRIES)
        val edit = prefs.edit()
        for (removeKey in toRemove) {
            edit.remove(removeKey)
        }
        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) {
            map[keys[i]] = values[i]
        }
        edit.putString(key, encode(CachedEntry(state, map, nowMs))).commit()
    }

    /**
     * 新規キー書き込み前に削除すべき旧世代・上限超過（古い順）のキー集合を計算する。
     * 全消去せず、超過分だけを古い順に剪定する。
     */
    internal fun selectEvictionKeys(
        existing: Map<String, String>,
        newKey: String,
        maxEntries: Int = MAX_STORED_ENTRIES,
    ): Set<String> {
        val removed = LinkedHashSet<String>()
        val featurePrefix = newKey.substringBefore('|') + "|"
        val survivors = ArrayList<Pair<String, Long>>()

        for ((existingKey, rawValue) in existing) {
            if (existingKey == newKey) continue
            if (existingKey.startsWith(featurePrefix)) {
                removed.add(existingKey)
            } else {
                val timestamp = decode(rawValue)?.updatedAtMs ?: 0L
                survivors.add(existingKey to timestamp)
            }
        }

        // 新規 1 件を加えた総数が上限以内に収まるよう、古い順に超過分だけ削除する
        val allowedSurvivors = (maxEntries - 1).coerceAtLeast(0)
        if (survivors.size > allowedSurvivors) {
            survivors.sortWith(compareBy<Pair<String, Long>> { it.second }.thenBy { it.first })
            val excess = survivors.size - allowedSurvivors
            for (i in 0 until excess) {
                removed.add(survivors[i].first)
            }
        }
        return removed
    }

    internal fun encode(state: String, bindings: Map<String, String>, updatedAtMs: Long = 0L): String =
        encode(CachedEntry(state, bindings, updatedAtMs))

    internal fun decodeRaw(raw: String): Pair<String, Map<String, String>>? =
        decode(raw)?.let { it.state to it.bindings }

    internal fun decodeWithTimestamp(raw: String): CachedEntry? = decode(raw)

    private fun encode(entry: CachedEntry): String = buildString {
        append(entry.state)
        if (entry.updatedAtMs > 0L) {
            append('|').append(entry.updatedAtMs)
        }
        for ((k, v) in entry.bindings) {
            append('\n').append(k).append('=').append(v)
        }
    }

    private fun decode(raw: String): CachedEntry? {
        val lines = raw.split('\n')
        val header = lines.firstOrNull() ?: return null
        val sepIndex = header.indexOf('|')
        val state = if (sepIndex >= 0) header.substring(0, sepIndex) else header
        if (state != STATE_READY && state != STATE_MISSING) return null
        val updatedAt = if (sepIndex >= 0) {
            header.substring(sepIndex + 1).toLongOrNull() ?: return null
        } else {
            0L
        }
        val bindings = LinkedHashMap<String, String>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            bindings[line.substring(0, sep)] = line.substring(sep + 1)
        }
        return CachedEntry(state, bindings, updatedAt)
    }
}
