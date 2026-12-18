package com.warmguard.checkin.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.StateStore
import com.warmguard.checkin.util.Notifier
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 每日定时任务（事件驱动）：
 * - 上班/下班提醒检查（morningPanic / eveningPanic）
 * - 上班/下班提醒截止（morningPanicUntil / eveningPanicUntil）
 * - “稍后提醒”一次性任务
 *
 * 使用 setExactAndAllowWhileIdle(RTC_WAKEUP)：深度休眠下也会唤醒设备；
 * 没有精确闹钟权限时降级为 setAndAllowWhileIdle。
 */
object AlarmScheduler {

    private const val TAG = "AlarmScheduler"

    const val ACTION_ALARM_CHECK = "com.warmguard.checkin.ALARM_CHECK"
    const val EXTRA_TYPE = "alarm_type"

    const val TYPE_MORNING = "morning_check"
    const val TYPE_EVENING = "evening_check"
    const val TYPE_MORNING_END = "morning_end"
    const val TYPE_EVENING_END = "evening_end"
    const val TYPE_SNOOZE = "snooze"
    const val TYPE_TEST = "test_reminder"

    private const val REQ_MORNING = 101
    private const val REQ_EVENING = 102
    private const val REQ_MORNING_END = 103
    private const val REQ_EVENING_END = 104
    private const val REQ_SNOOZE = 105
    private const val REQ_TEST = 106

    fun scheduleTest(ctx: Context) =
        schedule(ctx, REQ_TEST, TYPE_TEST, System.currentTimeMillis() + Reminder.SNOOZE_MS)

    fun cancelTest(ctx: Context) = cancel(ctx, REQ_TEST)

    /** 重新计算并写入全部下一次定时任务（重复调用会替换旧任务） */
    fun scheduleAll(
        ctx: Context,
        cfg: Config = ConfigStore.get(ctx).load(),
        st: DayState = StateStore(ctx).load(),
    ) {
        val now = LocalDateTime.now()
        schedule(ctx, REQ_MORNING, TYPE_MORNING, nextTrigger(now, cfg.morningPanic))
        schedule(ctx, REQ_EVENING, TYPE_EVENING, nextTrigger(now, cfg.eveningPanic))
        schedule(ctx, REQ_MORNING_END, TYPE_MORNING_END, nextTrigger(now, cfg.morningPanicUntil))
        schedule(ctx, REQ_EVENING_END, TYPE_EVENING_END, nextTrigger(now, cfg.eveningPanicUntil))

        if (Reminder.scheduleSnooze(cfg, st, System.currentTimeMillis())) {
            schedule(ctx, REQ_SNOOZE, TYPE_SNOOZE, st.snoozeUntil)
        } else {
            cancel(ctx, REQ_SNOOZE)
        }
    }

    fun cancelAll(ctx: Context) {
        for (req in intArrayOf(REQ_MORNING, REQ_EVENING, REQ_MORNING_END, REQ_EVENING_END, REQ_SNOOZE)) {
            cancel(ctx, req)
        }
    }

    /**
     * 计算 minutesOfDay（允许 >= 1440 表示次日）相对于 now 的下一次触发时刻。
     * 会检查前一天/当天/后一天的候选，正确处理跨零点的时间窗口。
     */
    fun nextTrigger(now: LocalDateTime, minutesOfDay: Int): Long {
        val base = now.toLocalDate().atStartOfDay()
        var best: LocalDateTime? = null
        for (d in -1..2) {
            val c = base.plusDays(d.toLong()).plusMinutes(minutesOfDay.toLong())
            if (c.isAfter(now) && (best == null || c.isBefore(best))) best = c
        }
        val target = best ?: base.plusDays(1).plusMinutes(minutesOfDay.toLong())
        return target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    private fun schedule(ctx: Context, req: Int, type: String, triggerAt: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pending(ctx, req, type, create = true) ?: return
        try {
            val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (exact && (type == TYPE_SNOOZE || type == TYPE_TEST)) {
                // 用户明确要求 5 分钟后再响，使用可见闹钟，避免待机下普通闹钟的频率限制。
                am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, Notifier.openAppIntent(ctx)), pi)
            } else if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (e: SecurityException) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } catch (_: Exception) {
            }
        } catch (e: Exception) {
            Log.w(TAG, "schedule $type failed: ${e.message}")
        }
    }

    private fun cancel(ctx: Context, req: Int) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pending(ctx, req, null, create = false) ?: return
        try {
            am.cancel(pi)
        } catch (_: Exception) {
        }
    }

    private fun pending(ctx: Context, req: Int, type: String?, create: Boolean): PendingIntent? {
        val i = Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_ALARM_CHECK)
        if (type != null) i.putExtra(EXTRA_TYPE, type)
        var flags = PendingIntent.FLAG_IMMUTABLE
        flags = flags or if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return try {
            PendingIntent.getBroadcast(ctx, req, i, flags)
        } catch (_: Exception) {
            null
        }
    }
}
