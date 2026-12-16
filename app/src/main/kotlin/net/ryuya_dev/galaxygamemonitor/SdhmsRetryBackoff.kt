package net.ryuya_dev.galaxygamemonitor

/** 設定取得から状態報告までの再試行回数を共有し、同時に予約する再試行は 1 件に限る。 */
internal class SdhmsRetryBackoff {
    private var attempts = 0
    private var pending = false

    fun nextDelayMs(): Long? {
        if (pending || attempts >= 4) return null
        pending = true
        val delay = 2_000L shl attempts
        attempts++
        return delay
    }

    fun onRetryStarted() {
        pending = false
    }

    fun reset() {
        attempts = 0
        pending = false
    }
}
