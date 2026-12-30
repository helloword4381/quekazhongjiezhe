package com.warmguard.checkin.util

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.warmguard.checkin.MainActivity
import com.warmguard.checkin.ReminderActivity
import com.warmguard.checkin.R
import com.warmguard.checkin.service.GuardService
import com.warmguard.checkin.service.Reminder
import com.warmguard.checkin.service.ReminderChoice

object Notifier {

    const val CH_STATUS = "guard_status"
    const val CH_RECORD = "guard_record"
    const val CH_PANIC = "guard_panic"

    const val ID_STATUS = 1001
    const val ID_RECORD = 2002
    const val ID_PANIC = 2003
    const val ID_WARN = 2004

    private const val WARM_ORANGE = 0xFFFF8A5B.toInt()
    private const val WARM_RED = 0xFFE2725B.toInt()

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CH_STATUS) == null) {
            val ch = NotificationChannel(CH_STATUS, "守护状态", NotificationManager.IMPORTANCE_LOW)
            ch.description = "常驻状态：显示今日打卡状态"
            ch.setShowBadge(false)
            ch.enableVibration(false)
            ch.setSound(null, null)
            nm.createNotificationChannel(ch)
        }
        if (nm.getNotificationChannel(CH_RECORD) == null) {
            val ch = NotificationChannel(CH_RECORD, "打卡记录确认", NotificationManager.IMPORTANCE_DEFAULT)
            ch.description = "识别到打卡通知后发出的确认"
            nm.createNotificationChannel(ch)
        }
        if (nm.getNotificationChannel(CH_PANIC) == null) {
            val ch = NotificationChannel(CH_PANIC, "未打卡提醒", NotificationManager.IMPORTANCE_HIGH)
            ch.description = "超过打卡时间仍未检测到打卡时的高优先级提醒"
            ch.enableVibration(false)
            ch.setSound(null, null)
            ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            nm.createNotificationChannel(ch)
        }
    }

    fun hasHighPriorityReminder(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val importance = nm.getNotificationChannel(CH_PANIC)?.importance ?: NotificationManager.IMPORTANCE_NONE
        return nm.areNotificationsEnabled() && importance >= NotificationManager.IMPORTANCE_HIGH
    }

    fun openAppIntent(ctx: Context): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            ctx, 0, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 常驻状态通知（前台服务使用） */
    fun status(ctx: Context, title: String, text: String): Notification {
        return NotificationCompat.Builder(ctx, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setColor(WARM_ORANGE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openAppIntent(ctx))
            .build()
    }

    /** 打卡记录确认通知 */
    fun record(ctx: Context, title: String, text: String) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        val n = NotificationCompat.Builder(ctx, CH_RECORD)
            .setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setColor(WARM_ORANGE)
            .setContentIntent(openAppIntent(ctx))
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(ID_RECORD, n)
        } catch (_: SecurityException) {
        }
    }

    /** 监听权限异常等提示通知 */
    fun warn(ctx: Context, title: String, text: String) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        val n = NotificationCompat.Builder(ctx, CH_RECORD)
            .setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setColor(WARM_ORANGE)
            .setContentIntent(openAppIntent(ctx))
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(ID_WARN, n)
        } catch (_: SecurityException) {
        }
    }

    fun cancelWarn(ctx: Context) {
        try {
            NotificationManagerCompat.from(ctx).cancel(ID_WARN)
        } catch (_: Exception) {
        }
    }

    /** 提醒声音和振动由 PanicController 跟随系统情景模式控制，通道自身保持无声。 */
    fun panic(ctx: Context, reminder: Reminder): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val popup = PendingIntent.getActivity(ctx, ID_PANIC, Intent(ctx, ReminderActivity::class.java), flags)
        val base = if (reminder.isTest) 30 else 20
        val go = PendingIntent.getActivity(ctx, base, ReminderActivity.goIntent(ctx, reminder), flags)
        val snooze = PendingIntent.getForegroundService(
            ctx, base + 1, GuardService.responseIntent(ctx, reminder, ReminderChoice.SNOOZE), flags
        )
        val title = reminder.title
        val text = when {
            reminder.isTest -> "本次测试不影响真实打卡，30 秒后自动结束"
            reminder.followUp -> "未打卡时每 5 分钟提醒一次，不响铃"
            else -> "点击“我马上去打”打开云之家"
        }
        return NotificationCompat.Builder(ctx, CH_PANIC)
            .setSmallIcon(R.drawable.ic_stat_heart)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColor(WARM_RED)
            .setContentIntent(popup)
            .setFullScreenIntent(popup, true)
            .addAction(R.drawable.ic_stat_heart, ReminderChoice.GO.label, go)
            .addAction(R.drawable.ic_stat_heart, ReminderChoice.SNOOZE.label, snooze)
            .build()
    }
}
