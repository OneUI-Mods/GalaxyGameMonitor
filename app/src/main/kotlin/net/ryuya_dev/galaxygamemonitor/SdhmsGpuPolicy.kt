package net.ryuya_dev.galaxygamemonitor

/** SDHMS 側の温度制御対象ドメイン（スタックキー名との対応）。 */
internal enum class ThermalDomain(val limiterName: String) {
    GPU("GPUFreqMax"),
    CPU("CPUFreqMax"),
    NPU("NPUStateMax"),
}

internal object SdhmsGpuPolicy {
    fun afterUpdate(oldBypass: Boolean, oldEnabled: Boolean, newBypass: Boolean, explicit: Boolean?): Boolean =
        newBypass && (explicit ?: (!oldBypass || oldEnabled))

    /** 指定ドメインに対する SPA / GameSDK のゲーム向け上限解除ルールかを判定する。 */
    fun isGameRelease(
        domain: ThermalDomain,
        scenario: String?,
        limiter: String?,
        temporary: Boolean,
        frequencies: IntArray?,
    ): Boolean {
        if ((scenario != "SPA" && scenario != "GameSDK") || limiter != domain.limiterName || !temporary) return false
        if (frequencies?.size != 1) return false
        val value = frequencies[0]
        return value == -1 || (domain == ThermalDomain.NPU && value == 0)
    }

    /** 既存呼び出し互換の GPU 向けゲーム上限解除判定。 */
    fun isGameRelease(scenario: String?, limiter: String?, temporary: Boolean, frequencies: IntArray?): Boolean =
        isGameRelease(ThermalDomain.GPU, scenario, limiter, temporary, frequencies)
}
