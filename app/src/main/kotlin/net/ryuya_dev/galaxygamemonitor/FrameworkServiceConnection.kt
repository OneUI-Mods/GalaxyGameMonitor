package net.ryuya_dev.galaxygamemonitor

import android.content.Context
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object FrameworkServiceConnection {
    private const val TAG = "OneUIModsBinder"
    private val registered = AtomicBoolean()

    // 初回接続まで生成せず、メタデータの取得後は待機スレッドを残さない。
    private val worker by lazy {
        ThreadPoolExecutor(1, 1, 1_000L, TimeUnit.MILLISECONDS, LinkedBlockingQueue()) { task ->
            Thread(task, "XposedServiceMetadata").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
    }

    fun register(context: Context) {
        if (!registered.compareAndSet(false, true)) return
        val applicationId = context.packageName
        XposedServiceHelper.registerListener(
            object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    // 接続通知の応答を待たせないように、サービスへの問い合わせを別スレッドで行う。
                    worker.execute {
                        try {
                            val api = service.apiVersion
                            val framework = service.frameworkName
                            val version = service.frameworkVersionCode
                            Log.i(TAG, "CONNECTED $applicationId api=$api framework=$framework version=$version")
                        } catch (error: RuntimeException) {
                            Log.w(TAG, "METADATA_UNAVAILABLE $applicationId", error)
                        }
                    }
                }

                override fun onServiceDied(service: XposedService) {
                    Log.w(TAG, "DISCONNECTED $applicationId")
                }
            },
        )
    }
}
