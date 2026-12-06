package net.ryuya_dev.galaxygamemonitor

import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.FieldUsingType
import java.lang.reflect.Modifier

/**
 * GOS（Game Optimizing Service）の IPM クラスを機能単位で DexKit 解決するリゾルバー。
 * 将来の One UI 更新でクラス名やフィールド名が難読化・改名されても自動追従する。
 */
internal object GosDexResolver {
    const val FEATURE_IPM = "gos_ipm"

    fun resolveIpm(bridge: DexKitBridge): Map<String, String>? {
        val known = bridge.getClassData("${GpuPerformanceSettings.GOS}.ipm.Ipm")
        val ipmClass = known ?: bridge.findClass {
            matcher {
                methods {
                    add {
                        paramTypes("java.lang.String", "int", "boolean")
                    }
                }
                fields {
                    add { type = "boolean" }
                }
            }
        }.singleOrNull { candidate ->
            candidate.methods.any {
                !Modifier.isStatic(it.modifiers) &&
                    it.paramTypeNames == listOf("java.lang.String", "int", "boolean") &&
                    it.usingStrings.any { s -> s.contains("IPM", ignoreCase = true) || s.contains("start", ignoreCase = true) }
            }
        } ?: return null

        val startMethod = ipmClass.methods.singleOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.paramTypeNames == listOf("java.lang.String", "int", "boolean") &&
                (method.name == "start" || ipmClass.methods.count {
                    !Modifier.isStatic(it.modifiers) && it.paramTypeNames == listOf("java.lang.String", "int", "boolean")
                } == 1)
        } ?: return null

        val stopMethod = ipmClass.methods.singleOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.paramTypeNames.isEmpty() &&
                method.name == "stop"
        } ?: return null

        val shouldRunField = ipmClass.fields.singleOrNull { field ->
            !Modifier.isStatic(field.modifiers) &&
                field.typeName == "boolean" &&
                field.name == "mShouldRun"
        } ?: startMethod.usingFields
            .filter { it.usingType == FieldUsingType.Write && it.field.declaredClassName == ipmClass.name && it.field.typeName == "boolean" }
            .map { it.field }
            .distinctBy { it.name }
            .singleOrNull { field ->
                stopMethod.usingFields.any {
                    it.usingType == FieldUsingType.Write &&
                        it.field.declaredClassName == ipmClass.name &&
                        it.field.name == field.name
                }
            } ?: return null

        return linkedMapOf(
            "ipmClass" to ipmClass.name,
            "startMethod" to startMethod.name,
            "stopMethod" to stopMethod.name,
            "shouldRunField" to shouldRunField.name,
        )
    }
}
