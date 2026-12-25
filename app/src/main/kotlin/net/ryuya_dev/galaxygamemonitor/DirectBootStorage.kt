package net.ryuya_dev.galaxygamemonitor

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager

/** DE 側の取得と移行を直列化し、移行前のインスタンスを使い回さない。 */
internal class PreferenceMigration {
    private val migratedNames = HashSet<String>()

    inline fun <T> read(
        name: String,
        open: () -> T,
        canMigrate: () -> Boolean,
        hasData: (T) -> Boolean,
        move: () -> Boolean,
    ): T = synchronized(migratedNames) {
        val current = open()
        if (name in migratedNames || !canMigrate()) return current
        // ロック解除前に保存した設定は CE 側の旧データより優先する。
        if (hasData(current)) {
            migratedNames.add(name)
            return current
        }
        if (!runCatching(move).getOrDefault(false)) return current
        open().also { migratedNames.add(name) }
    }
}

/** ユーザーのロック解除前でも使える端末保護ストレージを管理する。 */
internal object DirectBootStorage {
    private val migration = PreferenceMigration()
    private var application: Context? = null
    private var deviceContext: Context? = null

    @Synchronized
    fun deviceProtectedContext(context: Context): Context {
        if (context.isDeviceProtectedStorage) return context
        // 初期化中にアプリの Context を取得できない場合は、画面への参照を残さない。
        val app = context.applicationContext ?: return context.createDeviceProtectedStorageContext()
        if (application === app) deviceContext?.let { return it }
        val device = if (app.isDeviceProtectedStorage) app else app.createDeviceProtectedStorageContext()
        application = app
        deviceContext = device
        return device
    }

    fun sharedPreferences(context: Context, name: String): SharedPreferences {
        val device = deviceProtectedContext(context)
        return migration.read(
            name,
            open = { device.getSharedPreferences(name, Context.MODE_PRIVATE) },
            canMigrate = {
                !context.isDeviceProtectedStorage && runCatching {
                    context.getSystemService(UserManager::class.java)?.isUserUnlocked == true
                }.getOrDefault(false)
            },
            hasData = { it.all.isNotEmpty() },
            move = { device.moveSharedPreferencesFrom(context, name) },
        )
    }
}
