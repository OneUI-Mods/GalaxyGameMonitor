package net.ryuya_dev.galaxygamemonitor

import org.luckypray.dexkit.DexKitBridge
import java.lang.reflect.Modifier

/**
 * Game Booster 側のフック対象（設定画面・GOS テレメトリ接続）を機能ごとに DexKit で解決するリゾルバー群。
 */
internal object GameBoosterDexResolvers {
    const val FEATURE_SETTINGS = "gb_settings"
    const val FEATURE_TELEMETRY = "gb_telemetry"

    private const val KNOWN_SETTINGS_ACTIVITY = "${DisplaySettings.GAME_BOOSTER}.setting.ui.SettingGameBoosterMainActivity"
    private const val KNOWN_BINDING_MANAGER = "${DisplaySettings.GAME_BOOSTER}.data.GOSBindingManager"
    private const val KNOWN_GOS_INTERFACE = "com.samsung.android.game.gos.IGosService"

    fun resolveSettings(bridge: DexKitBridge): Map<String, String>? {
        val activityClass = bridge.getClassData(KNOWN_SETTINGS_ACTIVITY)
            ?: bridge.findClass {
                matcher {
                    superClass = "androidx.appcompat.app.AppCompatActivity"
                    usingStrings("SettingGameBoosterMainActivity")
                }
            }.singleOrNull()
            ?: return null
        val hasOnResume = activityClass.methods.any {
            !Modifier.isStatic(it.modifiers) && it.name == "onResume" && it.paramTypeNames.isEmpty() && it.returnTypeName == "void"
        }
        if (!hasOnResume) return null
        return linkedMapOf("activityClass" to activityClass.name)
    }

    fun resolveTelemetry(bridge: DexKitBridge): Map<String, String>? {
        val gosInterface = bridge.getClassData(KNOWN_GOS_INTERFACE)
            ?: bridge.findClass {
                matcher {
                    methods {
                        add {
                            name = "requestWithJson"
                            paramTypes("java.lang.String", "java.lang.String")
                            returnType = "java.lang.String"
                        }
                    }
                }
            }.singleOrNull { Modifier.isInterface(it.modifiers) }
            ?: return null

        val managerClass = bridge.getClassData(KNOWN_BINDING_MANAGER)
            ?: bridge.findClass {
                matcher {
                    interfaces { add("android.content.ServiceConnection") }
                    fields {
                        add { type = gosInterface.name }
                        add { type = "android.content.Context" }
                    }
                }
            }.singleOrNull()
            ?: return null

        return linkedMapOf(
            "managerClass" to managerClass.name,
            "gosInterface" to gosInterface.name,
        )
    }
}
