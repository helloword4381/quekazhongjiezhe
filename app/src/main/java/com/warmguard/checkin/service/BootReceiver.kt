package com.warmguard.checkin.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.StateStore

/** 开机 / 应用更新后恢复定时任务并拉起前台守护服务（需允许自启动） */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val cfg = ConfigStore.get(ctx).load()
        if (!cfg.watchEnabled) {
            AlarmScheduler.cancelAll(ctx)
            return
        }
        if (!cfg.autoStart) return
        // 重启后 AlarmManager 的闹钟会清空，这里重新注册全部定时任务
        AlarmScheduler.scheduleAll(ctx, cfg, StateStore(ctx).load())
        GuardService.start(ctx)
    }
}
