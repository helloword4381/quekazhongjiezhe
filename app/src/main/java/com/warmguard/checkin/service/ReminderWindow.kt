package com.warmguard.checkin.service

import android.app.Dialog
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.warmguard.checkin.R
import com.warmguard.checkin.ReminderActivity
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.StateStore
import com.warmguard.checkin.util.Notifier
import com.warmguard.checkin.util.OemCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 前台页面或系统全屏通知未显示时，补充本轮提醒。声音和通知由守护服务管理。 */
internal class ReminderWindow(private val ctx: Context, private val scope: CoroutineScope) {
    private var job: Job? = null
    private var current: Reminder? = null
    private var followUpUntil = 0L

    fun dismiss() {
        job?.cancel()
        job = null
        current = null
        followUpUntil = 0L
    }

    fun show(reminder: Reminder, until: Long) {
        if (!OemCompat.canShowOverlay(ctx)) return dismiss()
        if (current == reminder && followUpUntil == until) return
        dismiss()
        current = reminder
        followUpUntil = until
        job = scope.launch(Dispatchers.Main.immediate) {
            // 给系统全屏通知和前台页面优先展示的机会。同一轮刷新不会再次弹出。
            delay(500)
            if (!stillDue(reminder, until) || ReminderActivity.visible.value) return@launch
            try {
                if (!isUnlocked()) {
                    // 悬浮窗不能替代锁屏界面。仅在用户也允许全屏提醒时补发一次锁屏页面请求。
                    if (Notifier.hasHighPriorityReminder(ctx) && OemCompat.canShowFullScreen(ctx)) {
                        try {
                            ctx.startActivity(Intent(ctx, ReminderActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (e: RuntimeException) {
                            Log.w("ReminderWindow", "Lock screen reminder unavailable", e)
                        }
                    }
                    awaitUnlock()
                    if (!stillDue(reminder, until) || ReminderActivity.visible.value) return@launch
                }
                val dialog = createDialog(reminder, until)
                dialog.show()
                try {
                    // 用户从通知进入全屏提醒时，立即收起同一轮的悬浮窗。
                    ReminderActivity.visible.first { it }
                } finally {
                    dialog.dismiss()
                }
            } catch (e: RuntimeException) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                current = null // 下次刷新可重试，通知仍可操作。
                Log.w("ReminderWindow", "Popup unavailable, keeping reminder notification", e)
            }
        }
    }

    private fun isUnlocked() = ctx.getSystemService(PowerManager::class.java).isInteractive &&
        !ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    // 只在本轮弹窗有效期间等待解锁。打卡、超时、停止守护都会取消等待并注销接收器。
    private suspend fun awaitUnlock() {
        val unlocked = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (isUnlocked()) unlocked.complete(Unit)
            }
        }
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT).apply { addAction(Intent.ACTION_SCREEN_ON) }
        ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            if (!isUnlocked()) unlocked.await()
        } finally {
            ctx.unregisterReceiver(receiver)
        }
    }

    private fun stillDue(reminder: Reminder, until: Long): Boolean {
        if (current != reminder || followUpUntil != until || GuardService.reminder.value?.reminder != reminder ||
            !OemCompat.canShowOverlay(ctx)) return false
        // 测试由服务的 30 秒计时结束，不依赖真实打卡状态。
        if (reminder.isTest) return true
        val now = System.currentTimeMillis()
        val state = StateStore(ctx).load()
        if (reminder.followUp && (until <= now || state.followUpUntil != until)) return false
        return Reminder.current(ConfigStore.get(ctx).load(), state, now) == reminder
    }

    private fun createDialog(reminder: Reminder, until: Long): Dialog {
        val type = LayoutParams.TYPE_APPLICATION_OVERLAY
        val windowContext = if (Build.VERSION.SDK_INT >= 30) {
            val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            ctx.createDisplayContext(display).createWindowContext(type, null)
        } else ctx
        val dialog = Dialog(windowContext, android.R.style.Theme_Material_Light_Dialog_NoActionBar)
        val window = requireNotNull(dialog.window)
        window.setType(type)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setDimAmount(0.32f)
        dialog.setContentView(R.layout.follow_up_popup)
        // Floating themes otherwise let WRAP_CONTENT shrink the whole window to the app label.
        window.setLayout(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        dialog.setCanceledOnTouchOutside(false)
        dialog.findViewById<TextView>(R.id.follow_title).text = if (reminder.followUp) {
            windowContext.getString(R.string.follow_up_title, reminder.slot.label)
        } else reminder.title
        if (!reminder.followUp) {
            dialog.findViewById<TextView>(R.id.follow_note).setText(
                if (reminder.isTest) R.string.test_popup_note else R.string.first_popup_note
            )
        }
        fun snooze() {
            if (stillDue(reminder, until)) {
                ctx.startService(GuardService.responseIntent(ctx, reminder, ReminderChoice.SNOOZE))
            }
        }
        dialog.setOnCancelListener { snooze() }
        dialog.findViewById<Button>(R.id.follow_snooze).apply {
            setOnClickListener { snooze() }
        }
        dialog.findViewById<Button>(R.id.follow_go).apply {
            setOnClickListener {
                if (stillDue(reminder, until)) {
                    // 复用通知栏按钮的入口，打开云之家并重新计时，绝不代记打卡。
                    runCatching {
                        ctx.startActivity(ReminderActivity.goIntent(ctx, reminder).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure { Log.w("ReminderWindow", "Could not open reminder action", it) }
                }
            }
        }
        dialog.setOnKeyListener { _, key, event ->
            val down = key == KeyEvent.KEYCODE_VOLUME_DOWN
            if (!down && key != KeyEvent.KEYCODE_VOLUME_UP) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_DOWN) {
                GuardService.volumeKey(ctx, down, event.eventTime, event.repeatCount > 0)
            }
            true
        }
        return dialog
    }
}
