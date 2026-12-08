package net.ryuya_dev.galaxygamemonitor

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager

/**
 * Direct Boot 中（ユーザーロック解除前）でも安全に設定・キャッシュへアクセスするための
 * Device Protected Storage（DE ストレージ）ヘルパー。
 */
internal object DirectBootStorage {
    private val migratedNames = HashSet<String>()

    /** Device Protected Storage 用の Context を返す。 */
    fun deviceProtectedContext(context: Context): Context =
        if (context.isDeviceProtectedStorage) context else context.createDeviceProtectedStorageContext()

    /**
     * DE ストレージ上の SharedPreferences を取得する。
     * ユーザーロック解除後かつ DE 側がまだ空の場合のみ、旧 CE ストレージから設定を自動移行する。
     */
    fun sharedPreferences(context: Context, name: String): SharedPreferences {
        val deContext = deviceProtectedContext(context)
        val dePrefs = deContext.getSharedPreferences(name, Context.MODE_PRIVATE)
        if (!context.isDeviceProtectedStorage) {
            maybeMigrateFromCredentialStorage(context, deContext, dePrefs, name)
        }
        return dePrefs
    }

    private fun maybeMigrateFromCredentialStorage(
        ceContext: Context,
        deContext: Context,
        dePrefs: SharedPreferences,
        name: String,
    ) {
        synchronized(migratedNames) {
            if (name in migratedNames) return
            val unlocked = runCatching {
                ceContext.getSystemService(UserManager::class.java)?.isUserUnlocked == true
            }.getOrDefault(false)
            if (!unlocked) return
            migratedNames.add(name)
            // Direct Boot 中に DE 側へ既に書き込まれている場合は旧データで上書きしない
            if (dePrefs.all.isNotEmpty()) return
            runCatching { deContext.moveSharedPreferencesFrom(ceContext, name) }
        }
    }
}
