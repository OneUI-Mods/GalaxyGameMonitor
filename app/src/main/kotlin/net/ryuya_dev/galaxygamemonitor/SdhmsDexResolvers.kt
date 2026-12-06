package net.ryuya_dev.galaxygamemonitor

import android.util.Log
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.FieldUsingType
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Modifier

/**
 * SDHMS（Samsung Device Health Manager Service）内部の難読化クラス・メソッド・フィールドを
 * 機能ごと（スタック基盤 / GPU / CPU / NPU）に独立して DexKit で解決するリゾルバー群。
 * 難読化名を一切ハードコードせず、文字列アンカーと型・参照構造の一意一致のみで特定する。
 */
internal object SdhmsDexResolvers {
    const val FEATURE_STACK = "sdhms_stack"
    const val FEATURE_GPU = "sdhms_gpu"
    const val FEATURE_CPU = "sdhms_cpu"
    const val FEATURE_NPU = "sdhms_npu"

    private const val TAG = "GalaxyGameMonitor"
    private const val SEM_DVFS_MANAGER = "com.samsung.android.os.SemDvfsManager"

    private fun fail(step: String): Nothing? {
        Log.w(TAG, "DexKit SDHMS resolution missed step: $step")
        return null
    }

    // --- 機能 1: SIOP スタック・シナリオ基盤 ---
    fun resolveStack(bridge: DexKitBridge): Map<String, String>? {
        // 1. 一時ルールクラス（旧 j5.z4）を固有文字列アンカーで一意特定
        val temporaryClass = bridge.findClass {
            matcher {
                usingStrings("for_temporary", "and_release", "sensor_check")
            }
        }.singleOrNull() ?: return fail("temporaryClass")

        val limiterClass = temporaryClass.superClass ?: return fail("limiterClass")

        // 2. releaseValues (int[]) は temporaryClass 唯一の () -> int[] ゲッターが読むフィールド
        val releaseGetter = temporaryClass.methods.singleOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.paramTypeNames.isEmpty() &&
                method.returnTypeName == "int[]"
        } ?: return fail("releaseGetter")
        val releaseValuesField = releaseGetter.usingFields
            .map { it.field }
            .filter { it.declaredClassName == temporaryClass.name && it.typeName == "int[]" }
            .distinctBy { it.name }
            .singleOrNull() ?: return fail("releaseValuesField")

        // 3. temporary (boolean) は "for_temporary" を扱うメソッドが書き込む boolean フィールドのうち、
        //    static ブリッジ経由で複数クラス（または "POC" Runnable）から参照されるフィールド
        val flagSetter = temporaryClass.methods.singleOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.paramTypeNames == listOf("java.lang.String") &&
                method.returnTypeName == "void" &&
                method.usingStrings.containsAll(listOf("for_temporary", "and_release", "sensor_check"))
        } ?: return fail("flagSetter")
        val candidateBoolFields = flagSetter.usingFields
            .filter { it.usingType == FieldUsingType.Write && it.field.declaredClassName == temporaryClass.name && it.field.typeName == "boolean" }
            .map { it.field.name }
            .distinct()
        val tempFieldName = resolveTemporaryFlagField(bridge, temporaryClass, candidateBoolFields) ?: return fail("tempFieldName")

        // 4. ベースリミッタークラス（旧 j5.d4）: limiterClass のサブクラスで "SIOP_MS_PID" を持つ
        val baseClass = bridge.findClass {
            matcher {
                superClass = limiterClass.name
                usingStrings("SIOP_MS_PID")
            }
        }.singleOrNull() ?: return fail("baseClass")

        // 5. limiterClass の非 static String フィールド（リミッター名）とシナリオ基底型フィールド
        val limiterNameField = limiterClass.fields.singleOrNull { field ->
            !Modifier.isStatic(field.modifiers) && field.typeName == "java.lang.String"
        } ?: return fail("limiterNameField")

        // シナリオ基底クラス（旧 j5.a）: limiterClass が持つフィールドのうち、()String と ()boolean を持つ自前型
        val scenarioField = limiterClass.fields.filter { field ->
            !Modifier.isStatic(field.modifiers) &&
                field.typeName.contains('.') &&
                !field.typeName.startsWith("java.") &&
                !field.typeName.startsWith("android.") &&
                !field.typeName.contains('[')
        }.singleOrNull { field ->
            val target = bridge.getClassData(field.typeName) ?: return@singleOrNull false
            val hasNameGetter = target.methods.count {
                !Modifier.isStatic(it.modifiers) && it.name != "toString" &&
                    it.paramTypeNames.isEmpty() && it.returnTypeName == "java.lang.String"
            } == 1
            val hasActiveGetter = target.methods.count {
                !Modifier.isStatic(it.modifiers) &&
                    it.paramTypeNames.isEmpty() && it.returnTypeName == "boolean"
            } == 1
            val hasVectorField = target.fields.any { !Modifier.isStatic(it.modifiers) && it.typeName == "java.util.Vector" }
            hasNameGetter && hasActiveGetter && hasVectorField
        } ?: return fail("scenarioField")

        val scenarioBaseClass = bridge.getClassData(scenarioField.typeName) ?: return fail("scenarioBaseClass")
        val scenarioClass = bridge.findClass {
            matcher {
                superClass = scenarioBaseClass.name
                interfaces { add("java.lang.Comparable") }
            }
        }.singleOrNull() ?: return fail("scenarioClass")

        val scenarioNameMethod = scenarioBaseClass.methods.singleOrNull {
            !Modifier.isStatic(it.modifiers) && it.name != "toString" &&
                it.paramTypeNames.isEmpty() && it.returnTypeName == "java.lang.String"
        } ?: return fail("scenarioNameMethod")
        val scenarioActiveMethod = scenarioBaseClass.methods.singleOrNull {
            !Modifier.isStatic(it.modifiers) &&
                it.paramTypeNames.isEmpty() && it.returnTypeName == "boolean"
        } ?: return fail("scenarioActiveMethod")

        // 6. スタッククラス（旧 j5.q3）: HashMap + Object フィールドを持ち、(limiterClass)->void の add/remove を持つ
        val stackClass = bridge.findClass {
            matcher {
                fields {
                    add { type = "java.util.HashMap" }
                    add { type = "java.lang.Object" }
                }
                methods {
                    add {
                        paramTypes(limiterClass.name)
                        returnType = "void"
                    }
                }
            }
        }.singleOrNull { candidate ->
            val mutators = candidate.methods.filter {
                !Modifier.isStatic(it.modifiers) &&
                    it.paramTypeNames == listOf(limiterClass.name) &&
                    it.returnTypeName == "void"
            }
            mutators.size == 2
        } ?: return fail("stackClass")

        val stackMutators = stackClass.methods.filter {
            !Modifier.isStatic(it.modifiers) &&
                it.paramTypeNames == listOf(limiterClass.name) &&
                it.returnTypeName == "void"
        }
        val addMethod = stackMutators.singleOrNull { method ->
            method.invokes.any { it.declaredClassName == "java.util.ArrayList" && it.name == "add" }
        } ?: return fail("addMethod")
        val removeMethod = stackMutators.singleOrNull { method ->
            method.invokes.any { it.declaredClassName == "java.util.ArrayList" && it.name == "remove" }
        } ?: return fail("removeMethod")
        val stacksField = stackClass.fields.singleOrNull { !Modifier.isStatic(it.modifiers) && it.typeName == "java.util.HashMap" }
            ?: return fail("stacksField")
        val monitorField = stackClass.fields.singleOrNull { !Modifier.isStatic(it.modifiers) && it.typeName == "java.lang.Object" }
            ?: return fail("monitorField")

        // 7. マネージャークラス（旧 j5.m4）: stackClass フィールド・Context・Handler・singleton()・init(Context, Handler)
        val managerClass = bridge.findClass {
            matcher {
                fields {
                    add { type = stackClass.name }
                    add { type = "android.content.Context" }
                    add { type = "android.os.Handler" }
                }
                methods {
                    add {
                        paramTypes("android.content.Context", "android.os.Handler")
                        returnType = "void"
                    }
                }
            }
        }.singleOrNull() ?: return fail("managerClass")

        val managerSingletonMethod = managerClass.methods.singleOrNull {
            Modifier.isStatic(it.modifiers) &&
                it.paramTypeNames.isEmpty() &&
                it.returnTypeName == managerClass.name
        } ?: return fail("managerSingletonMethod")
        val managerInitMethod = managerClass.methods.singleOrNull {
            !Modifier.isStatic(it.modifiers) &&
                it.paramTypeNames == listOf("android.content.Context", "android.os.Handler") &&
                it.returnTypeName == "void"
        } ?: return fail("managerInitMethod")
        val managerContextField = managerClass.fields.singleOrNull { !Modifier.isStatic(it.modifiers) && it.typeName == "android.content.Context" }
            ?: return fail("managerContextField")
        val managerHandlerField = managerClass.fields.singleOrNull { !Modifier.isStatic(it.modifiers) && it.typeName == "android.os.Handler" }
            ?: return fail("managerHandlerField")
        val managerStackField = managerClass.fields.singleOrNull { !Modifier.isStatic(it.modifiers) && it.typeName == stackClass.name }
            ?: return fail("managerStackField")

        // 8. リミッター登録クラス（旧 j5.o3）: "GPUFreqMax" / "CPUFreqMax" / "Charging" を登録し、静的自身インスタンスを持つ
        val limitsClass = bridge.findClass {
            matcher {
                usingStrings("GPUFreqMax", "CPUFreqMax", "Charging")
            }
        }.singleOrNull { candidate ->
            candidate.fields.any { Modifier.isStatic(it.modifiers) && it.typeName == candidate.name }
        } ?: return fail("limitsClass")
        val limitsSingletonField = limitsClass.fields.singleOrNull {
            Modifier.isStatic(it.modifiers) && it.typeName == limitsClass.name
        } ?: return fail("limitsSingletonField")
        // limiterClass のリミッター実行基底型（旧 j5.n2）を取得し、getLimit(String) を一意特定する
        val limiterExecField = limiterClass.fields.singleOrNull { field ->
            !Modifier.isStatic(field.modifiers) &&
                field.name != limiterNameField.name &&
                field.name != scenarioField.name &&
                field.typeName.contains('.') &&
                !field.typeName.startsWith("java.") &&
                !field.typeName.startsWith("android.") &&
                !field.typeName.contains('[')
        } ?: return fail("limiterExecField")
        val getLimitMethod = limitsClass.methods.singleOrNull {
            !Modifier.isStatic(it.modifiers) &&
                it.paramTypeNames == listOf("java.lang.String") &&
                it.returnTypeName == limiterExecField.typeName
        } ?: return fail("getLimitMethod")

        return linkedMapOf(
            "stackType" to stackClass.name,
            "addMethod" to addMethod.name,
            "removeMethod" to removeMethod.name,
            "stacksField" to stacksField.name,
            "monitorField" to monitorField.name,
            "limiterType" to limiterClass.name,
            "limiterNameField" to limiterNameField.name,
            "limiterScenarioField" to scenarioField.name,
            "temporaryType" to temporaryClass.name,
            "releaseValuesField" to releaseValuesField.name,
            "temporaryField" to tempFieldName,
            "scenarioBaseType" to scenarioBaseClass.name,
            "scenarioType" to scenarioClass.name,
            "scenarioNameMethod" to scenarioNameMethod.name,
            "scenarioActiveMethod" to scenarioActiveMethod.name,
            "baseType" to baseClass.name,
            "managerType" to managerClass.name,
            "managerSingletonMethod" to managerSingletonMethod.name,
            "managerInitMethod" to managerInitMethod.name,
            "managerContextField" to managerContextField.name,
            "managerHandlerField" to managerHandlerField.name,
            "managerStackField" to managerStackField.name,
            "limitsType" to limitsClass.name,
            "limitsSingletonField" to limitsSingletonField.name,
            "getLimitMethod" to getLimitMethod.name,
            "limiterBaseType" to limiterExecField.typeName,
        )
    }

    private fun resolveTemporaryFlagField(
        bridge: DexKitBridge,
        temporaryClass: ClassData,
        candidates: List<String>,
    ): String? {
        if (candidates.isEmpty()) return null
        // static (temporaryClass) -> boolean のブリッジメソッドから参照元の多い（"POC" Runnable を含む）ものを特定する
        val bridges = temporaryClass.methods.filter { method ->
            Modifier.isStatic(method.modifiers) &&
                method.paramTypeNames == listOf(temporaryClass.name) &&
                method.returnTypeName == "boolean"
        }
        val byBridge = bridges.mapNotNull { bridgeMethod ->
            val field = bridgeMethod.usingFields
                .filter { it.field.declaredClassName == temporaryClass.name && it.field.typeName == "boolean" }
                .map { it.field.name }
                .distinct()
                .singleOrNull() ?: return@mapNotNull null
            if (field !in candidates) return@mapNotNull null
            val callerClasses = bridgeMethod.callers.map { it.declaredClassName }.distinct()
            val hasPocRunnable = callerClasses.any { clsName ->
                val cls = bridge.getClassData(clsName) ?: return@any false
                cls.interfaces.any { it.name == "java.lang.Runnable" } &&
                    cls.methods.any { m -> m.usingStrings.contains("POC") }
            }
            Triple(field, hasPocRunnable, callerClasses.size)
        }
        val pocMatches = byBridge.filter { it.second }
        if (pocMatches.size == 1) return pocMatches[0].first
        val maxCallers = byBridge.maxOfOrNull { it.third } ?: return null
        val mostCalled = byBridge.filter { it.third == maxCallers }
        return mostCalled.singleOrNull()?.first
    }

    // --- 機能 2: GPU リミッター（SIOP_GPU_FREQ_MAX） ---
    fun resolveGpuLimiter(bridge: DexKitBridge): Map<String, String>? =
        resolveDvfsLimiter(
            bridge = bridge,
            classAnchors = listOf("SIOP_GPU_FREQ_MAX", "limitGPUFreq:: freq = "),
            applyAnchor = "limitGPUFreq:: freq = ",
            expectedParams = listOf("int", "boolean"),
        )

    // --- 機能 3: CPU リミッター（SIOP_ARM_MAX） ---
    fun resolveCpuLimiter(bridge: DexKitBridge): Map<String, String>? =
        resolveDvfsLimiter(
            bridge = bridge,
            classAnchors = listOf("SIOP_ARM_MAX", "limitCPUFreq:: freq = "),
            applyAnchor = "limitCPUFreq:: freq = ",
            expectedParams = listOf("int", "boolean"),
        )

    // --- 機能 4: NPU リミッター（SIOP_NPU_STATE_MAX） ---
    fun resolveNpuLimiter(bridge: DexKitBridge): Map<String, String>? =
        resolveDvfsLimiter(
            bridge = bridge,
            classAnchors = listOf("SIOP_NPU_STATE_MAX"),
            applyAnchor = null,
            expectedParams = listOf("int"),
        )

    private fun resolveDvfsLimiter(
        bridge: DexKitBridge,
        classAnchors: List<String>,
        applyAnchor: String?,
        expectedParams: List<String>,
    ): Map<String, String>? {
        val limiterClass = bridge.findClass {
            matcher {
                usingStrings(classAnchors)
                fields {
                    add { type = SEM_DVFS_MANAGER }
                }
            }
        }.singleOrNull() ?: return null

        val dvfsField = limiterClass.fields.singleOrNull {
            !Modifier.isStatic(it.modifiers) && it.typeName == SEM_DVFS_MANAGER
        } ?: return null

        val applyMethod = limiterClass.methods.singleOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.paramTypeNames == expectedParams &&
                method.returnTypeName == "void" &&
                (applyAnchor == null || method.usingStrings.contains(applyAnchor)) &&
                method.invokes.any { it.declaredClassName == SEM_DVFS_MANAGER && it.name == "acquire" } &&
                method.invokes.any { it.declaredClassName == SEM_DVFS_MANAGER && it.name == "release" }
        } ?: return null

        // held フラグは applyMethod 内で書き込みのみ行われる boolean フィールド（読み取り条件には使われない）
        val readBools = applyMethod.usingFields
            .filter { it.usingType == FieldUsingType.Read && it.field.declaredClassName == limiterClass.name && it.field.typeName == "boolean" }
            .map { it.field.name }
            .toSet()
        val writeOnlyBools = applyMethod.usingFields
            .filter { it.usingType == FieldUsingType.Write && it.field.declaredClassName == limiterClass.name && it.field.typeName == "boolean" }
            .map { it.field.name }
            .distinct()
            .filter { it !in readBools }
        val heldField = writeOnlyBools.singleOrNull() ?: return null

        // applyMethod が呼ぶ静的セッター (int)->void から、同一 static int フィールドを読む静的ゲッター ()->int を特定
        val (valuesType, valueGetterMethod) = resolveValueGetter(bridge, applyMethod, limiterClass.name) ?: return null

        return linkedMapOf(
            "limitType" to limiterClass.name,
            "applyMethod" to applyMethod.name,
            "applyParams" to expectedParams.joinToString(","),
            "dvfsField" to dvfsField.name,
            "heldField" to heldField,
            "valuesType" to valuesType,
            "valueGetterMethod" to valueGetterMethod,
        )
    }

    private fun resolveValueGetter(
        bridge: DexKitBridge,
        applyMethod: MethodData,
        limiterClassName: String,
    ): Pair<String, String>? {
        val staticSetters = applyMethod.invokes.filter { invoked ->
            Modifier.isStatic(invoked.modifiers) &&
                invoked.declaredClassName != limiterClassName &&
                !invoked.declaredClassName.startsWith("java.") &&
                !invoked.declaredClassName.startsWith("android.") &&
                invoked.paramTypeNames == listOf("int") &&
                invoked.returnTypeName == "void"
        }.distinctBy { "${it.declaredClassName}#${it.name}" }

        val matches = staticSetters.mapNotNull { setter ->
            val holderClass = bridge.getClassData(setter.declaredClassName) ?: return@mapNotNull null
            val writtenField = setter.usingFields
                .filter { it.usingType == FieldUsingType.Write && it.field.declaredClassName == holderClass.name && it.field.typeName == "int" }
                .map { it.field.name }
                .distinct()
                .singleOrNull() ?: return@mapNotNull null
            val getter = holderClass.methods.singleOrNull { candidate ->
                Modifier.isStatic(candidate.modifiers) &&
                    candidate.paramTypeNames.isEmpty() &&
                    candidate.returnTypeName == "int" &&
                    candidate.usingFields.any {
                        it.usingType == FieldUsingType.Read &&
                            it.field.declaredClassName == holderClass.name &&
                            it.field.name == writtenField
                    }
            } ?: return@mapNotNull null
            holderClass.name to getter.name
        }.distinct()

        return matches.singleOrNull()
    }
}
