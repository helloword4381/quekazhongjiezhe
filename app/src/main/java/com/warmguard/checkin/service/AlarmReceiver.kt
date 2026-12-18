package com.warmguard.checkin.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.warmguard.checkin.data.ConfigStore

/** 接收 AlarmManager 的定时检查任务，转交给前台守护服务处理 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        if (intent?.action != AlarmScheduler.ACTION_ALARM_CHECK) return
        val type = intent.getStringExtra(AlarmScheduler.EXTRA_TYPE) ?: return
        if (type == AlarmScheduler.TYPE_TEST) {
            GuardService.testReminder(ctx)
            return
        }
        val cfg = ConfigStore.get(ctx).load()
        if (!cfg.watchEnabled) {
            AlarmScheduler.cancelAll(ctx)
            return
        }
        GuardService.onAlarm(ctx, type)
    }
}
