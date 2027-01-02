package net.ryuya_dev.galaxygamemonitor

import android.os.Handler
import android.os.SystemClock
import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.InlineDeoptimizer
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.IdentityHashMap

/** SDHMS の GPU / CPU / NPU 上限要求へ HAL タイムアウト（30 秒リース）を付与し、異常終了時の孤児ロックを防ぐ。 */
internal class SdhmsGpuRequestLease(
    private val module: XposedModule,
    loader: ClassLoader,
    private val isLeaseActiveFor: (ThermalDomain) -> Boolean,
    private val handler: () -> Handler,
) {
    /** 各リミッタークラス（GPU: j5.e2 / CPU: j5.c1 / NPU: j5.q2）のリース対象定義。 */
    internal class Target(
        val domain: ThermalDomain,
        val applyLimit: Method,
        val dvfsField: Field,
        val heldField: Field,
        val requestedValue: Method,
        val expectedDvfsType: Int? = null,
    )

    private val dvfsType = loader.loadClass("com.samsung.android.os.SemDvfsManager")
    private val hyper = loader.loadClass("com.samsung.android.os.SemDvfsHyPerManager")
    private val acquire = dvfsType.getDeclaredMethod("acquire", Int::class.javaPrimitiveType).apply {
        check(returnType == Void.TYPE)
    }
    private val typeField = dvfsType.getDeclaredField("mType").apply {
        check(type == Int::class.javaPrimitiveType)
        isAccessible = true
    }

    private class NativeCall(val dvfs: Any) {
        var sentAt: Long? = null
    }

    private val activeCall = ThreadLocal<NativeCall>()
    private val lock = Any()
    private val renewals = IdentityHashMap<Any, Renewal>()
    @Volatile private var retired = false

    fun dvfsFieldOf(limiterType: Class<*>, fieldName: String = "d"): Field = limiterType.getDeclaredField(fieldName).apply {
        check(type == dvfsType)
        isAccessible = true
    }

    fun install(
        targets: List<Target>,
        deoptSession: AutoDeoptSession? = null,
        transaction: HookTransaction? = null,
    ) {
        // 既に JIT/AOT コンパイル済みの呼び出し元からもタイムアウト付きの取得フックを経由させる。
        transaction?.addCleanup { retire() }
        val callers = targets.map { it.applyLimit } + listOf(hyper.getDeclaredMethod("acquire"))
        deoptSession?.deoptimizeSync(callers) ?: InlineDeoptimizer.deoptimizeExecutables(module, callers)
        val handle = module.hook(acquire).setId("sdhms-gpu-timed-acquire").intercept { chain ->
            val call = activeCall.get()
            if (retired || call == null || chain.thisObject !== call.dvfs ||
                chain.args.firstOrNull() != STOCK_NO_TIMEOUT
            ) {
                chain.proceed()
            } else {
                chain.proceed(arrayOf(TIMEOUT_MS)).also { call.sentAt = SystemClock.uptimeMillis() }
            }
        }
        transaction?.addHook(handle)
        deoptSession?.record(acquire)
        deoptSession?.deoptimizeClassesSync(dvfsType, hyper)
    }

    fun apply(target: Target, limiter: Any, chain: Chain): Any? = synchronized(limiter) {
        val dvfs = if (retired) null else runCatching { owner(target, limiter) }.getOrNull()
        if (dvfs == null) return@synchronized chain.proceed()
        val call = NativeCall(dvfs)
        val previous = activeCall.get()
        activeCall.set(call)
        val result = try {
            chain.proceed()
        } finally {
            if (previous == null) activeCall.remove() else activeCall.set(previous)
        }
        followSafely(target, limiter, dvfs, call.sentAt)
        result
    }

    fun adopt(target: Target, limiter: Any) = synchronized(limiter) {
        if (retired) return@synchronized
        runCatching { owner(target, limiter) }.getOrNull()?.let { followSafely(target, limiter, it, null) }
    }

    fun release(limiter: Any) = synchronized(lock) {
        clearRenewal(limiter)
    }

    fun retire() = synchronized(lock) {
        retired = true
        for (renewal in renewals.values) {
            renewal.worker.removeCallbacks(renewal)
        }
        renewals.clear()
    }

    private fun owner(target: Target, limiter: Any): Any? = target.dvfsField.get(limiter)?.takeIf {
        it.javaClass == hyper && (target.expectedDvfsType == null || typeField.getInt(it) == target.expectedDvfsType)
    }

    private fun followSafely(target: Target, limiter: Any, dvfs: Any, sentAt: Long?) {
        runCatching { follow(target, limiter, dvfs, sentAt) }
            .onFailure { Log.w(TAG, "Could not track the SDHMS ${target.domain.name} request timeout", it) }
    }

    private fun follow(target: Target, limiter: Any, dvfs: Any, sentAt: Long?) = synchronized(lock) {
        if (retired) return@synchronized
        val current = renewals[limiter]
        if (!target.heldField.getBoolean(limiter)) {
            if (current != null) clearRenewal(limiter)
            return@synchronized
        }
        val requested = target.requestedValue.invoke(null) as Int
        if (current != null) {
            val changed = current.ceiling != requested
            current.ceiling = requested
            if (sentAt != null) current.sentAt = sentAt
            if (sentAt == null && changed) {
                // 最適化されたネイティブ呼び出しで acquire フックを経由しなかった場合に即時リース化する
                current.sentAt = null
                current.schedule(0)
            }
            return@synchronized
        }
        val next = Renewal(target, handler(), limiter, dvfs, requested, sentAt)
        renewals[limiter] = next
        next.schedule(if (sentAt == null) 0 else RENEW_MS)
    }

    private fun clearRenewal(limiter: Any) {
        renewals.remove(limiter)?.let { it.worker.removeCallbacks(it) }
    }

    private inner class Renewal(
        val target: Target,
        val worker: Handler,
        val limiter: Any,
        val dvfs: Any,
        var ceiling: Int,
        var sentAt: Long?,
    ) : Runnable {
        fun schedule(wait: Long) {
            worker.removeCallbacks(this)
            if (!worker.postDelayed(this, wait)) clearRenewal(limiter)
        }

        override fun run() {
            // 解除と競合した要求や最後の保留ルールの削除も拾う。判定はリミッターのロック取得前に行う。
            val active = isLeaseActiveFor(target.domain)
            synchronized(limiter) {
                synchronized(lock) {
                    if (retired || renewals[limiter] !== this) return
                    if (!active || !target.heldField.getBoolean(limiter)) {
                        clearRenewal(limiter)
                        return
                    }
                    val now = SystemClock.uptimeMillis()
                    val wait = sentAt?.let { RENEW_MS - (now - it) } ?: 0L
                    if (wait > 0L) {
                        schedule(wait)
                        return
                    }
                    // 元の Samsung クライアントと同一 REQID のまま直近値でタイムアウトを延長する
                    val renewed = runCatching { acquire.invoke(dvfs, TIMEOUT_MS) }
                        .onFailure { Log.w(TAG, "Could not renew the SDHMS ${target.domain.name} request timeout", it) }
                        .isSuccess
                    if (renewed) sentAt = SystemClock.uptimeMillis()
                    schedule(if (renewed) RENEW_MS else RETRY_MS)
                }
            }
        }
    }

    companion object {
        private const val TAG = "GalaxyGameMonitor"
        internal const val GPU_MAX = 536875010
        private const val STOCK_NO_TIMEOUT = -999
        private const val TIMEOUT_MS = 30_000
        private const val RENEW_MS = 10_000L
        private const val RETRY_MS = 1_000L
    }
}
