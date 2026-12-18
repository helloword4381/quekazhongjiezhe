package com.warmguard.checkin.service

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.annotation.MainThread
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.util.Notifier
import com.warmguard.checkin.util.OemCompat

/** 同一进程的页面、守护服务和监听回调共享一轮重连，页面退出不打断重试。 */
@MainThread
internal object ListenerRecovery {
    private const val TAG = "ListenerRecovery"
    private val handler = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null
    var failed = false
        private set

    fun cancel() {
        pending?.let { handler.removeCallbacks(it) }
        pending = null
        failed = false
    }

    private fun canRetry(ctx: Context) = !CheckInNotificationListener.connected &&
        ConfigStore.get(ctx).load().watchEnabled && OemCompat.hasNotificationAccess(ctx)

    fun ensure(ctx: Context, retryFailed: Boolean = false) {
        val app = ctx.applicationContext
        if (!canRetry(app)) {
            cancel()
            return
        }
        if (pending != null || (failed && !retryFailed)) return
        failed = false
        Notifier.cancelWarn(app)
        val component = ComponentName(app, CheckInNotificationListener::class.java)
        val task = object : Runnable {
            var attempt = 0

            override fun run() {
                if (pending !== this) return
                if (!canRetry(app)) {
                    cancel()
                    return
                }
                if (++attempt > 3) {
                    pending = null
                    failed = true
                    Notifier.warn(app, "通知监听暂未连接", "通知使用权已开启，请打开应用，在设置中重试连接")
                    GuardService.refresh(app)
                    return
                }
                // 系统可能仍认为组件已绑定，此时仅 requestRebind 可能无效。
                // Android 14 起可按组件解绑，紧接着重新请求绑定，不改系统授权。
                if (attempt == 2 && Build.VERSION.SDK_INT >= 34) {
                    try {
                        NotificationListenerService.requestUnbind(component)
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Listener unbind unavailable", e)
                    }
                }
                try {
                    NotificationListenerService.requestRebind(component)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Listener rebind attempt $attempt failed", e)
                }
                if (pending === this) {
                    handler.postDelayed(this, when (attempt) {
                        1 -> 3_000L
                        2 -> 6_000L
                        else -> 8_000L
                    })
                }
            }
        }
        pending = task
        handler.postDelayed(task, 1_000L)
    }
}
