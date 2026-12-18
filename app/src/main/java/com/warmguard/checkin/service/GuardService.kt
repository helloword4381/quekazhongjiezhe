package com.warmguard.checkin.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.StateStore
import com.warmguard.checkin.util.Notifier
import com.warmguard.checkin.util.OemCompat
import com.warmguard.checkin.util.TimeUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 前台守护服务（事件驱动，无轮询循环）：
 * 1. 维持常驻状态通知；
 * 2. 接收打卡通知 / AlarmManager 定时任务 / 用户操作等事件后即时评估状态；
 * 3. 仅在未打卡提醒期间驱动 PanicController 响铃，平时不持有 WakeLock。
 */
class GuardService : Service() {

    companion object {
        private const val TAG = "GuardService"

        const val ACTION_START = "com.warmguard.checkin.ACTION_START"
        const val ACTION_REFRESH = "com.warmguard.checkin.ACTION_REFRESH"
        const val ACTION_STOP = "com.warmguard.checkin.ACTION_STOP"
        const val ACTION_SILENCE_MORNING = "com.warmguard.checkin.ACTION_SILENCE_MORNING"
        const val ACTION_SILENCE_EVENING = "com.warmguard.checkin.ACTION_SILENCE_EVENING"
        const val ACTION_SNOOZE = "com.warmguard.checkin.ACTION_SNOOZE"
        const val ACTION_ALARM_CHECK = "com.warmguard.checkin.ACTION_ALARM_CHECK"
        const val EXTRA_ALARM_TYPE = "alarm_type"

        private const val SNOOZE_MINUTES = 10

        fun start(ctx: Context) {
            val i = Intent(ctx, GuardService::class.java).setAction(ACTION_START)
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                Log.w(TAG, "start failed: ${e.message}")
            }
        }

        /** 由闹钟广播在检查/截止/稍后提醒时间点触发 */
        fun onAlarm(ctx: Context, type: String) {
            val i = Intent(ctx, GuardService::class.java)
                .setAction(ACTION_ALARM_CHECK)
                .putExtra(EXTRA_ALARM_TYPE, type)
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                Log.w(TAG, "onAlarm FGS failed: ${e.message}")
                try {
                    ctx.startService(i)
                } catch (e2: Exception) {
                    Log.w(TAG, "onAlarm startService failed: ${e2.message}")
                }
            }
        }

        /** 普通事件刷新（打卡通知到达、权限变化等） */
        fun refresh(ctx: Context) {
            val i = Intent(ctx, GuardService::class.java).setAction(ACTION_REFRESH)
            try {
                ctx.startService(i)
            } catch (e: Exception) {
                try {
                    ContextCompat.startForegroundService(ctx, i)
                } catch (e2: Exception) {
                    Log.w(TAG, "refresh failed: ${e2.message}")
                }
            }
        }

        fun stop(ctx: Context) {
            val i = Intent(ctx, GuardService::class.java).setAction(ACTION_STOP)
            try {
                ctx.startService(i)
            } catch (e: Exception) {
                Log.w(TAG, "stop failed: ${e.message}")
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var panic: PanicController

    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannels(this)
        panic = PanicController(this)
        val noti = Notifier.status(this, "打卡守护启动中…", "正在读取今日状态")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                Notifier.ID_STATUS,
                noti,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(Notifier.ID_STATUS, noti)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdown()
                return START_NOT_STICKY
            }
            ACTION_SILENCE_MORNING -> {
                silence(true)
                evaluateAndSchedule()
            }
            ACTION_SILENCE_EVENING -> {
                silence(false)
                evaluateAndSchedule()
            }
            ACTION_SNOOZE -> {
                snooze(SNOOZE_MINUTES)
                evaluateAndSchedule()
            }
            ACTION_ALARM_CHECK -> handleAlarm(intent.getStringExtra(EXTRA_ALARM_TYPE))
            else -> evaluateAndSchedule()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        try {
            panic.stop()
        } catch (_: Exception) {
        }
        scope.cancel()
        super.onDestroy()
    }

    // ---------- 事件评估 ----------

    private fun evaluateAndSchedule() {
        val cfg = ConfigStore.get(this).load()
        val store = StateStore(this)
        val st = ensureToday(store, cfg)
        evaluate(cfg, st)
        if (cfg.watchEnabled) {
            AlarmScheduler.scheduleAll(this, cfg, StateStore(this).load())
        } else {
            AlarmScheduler.cancelAll(this)
        }
    }

    private fun handleAlarm(type: String?) {
        val cfg = ConfigStore.get(this).load()
        if (!cfg.watchEnabled) {
            evaluateAndSchedule()
            return
        }
        val store = StateStore(this)
        var st = ensureToday(store, cfg)
        val now = System.currentTimeMillis()
        if (st.snoozeUntil > 0 && (type == AlarmScheduler.TYPE_SNOOZE || st.snoozeUntil <= now)) {
            st = st.copy(snoozeUntil = 0L)
            store.save(st)
        }
        evaluate(cfg, st)
        AlarmScheduler.scheduleAll(this, cfg, StateStore(this).load())
    }

    private fun evaluate(cfg: Config, st: DayState) {
        val now = LocalDateTime.now()
        val adj = TimeUtil.businessMinutes(now.toLocalTime(), cfg.morningStart)
        val snoozed = st.snoozeUntil > System.currentTimeMillis()

        val morningNeed = !st.morningDone && !st.morningSilenced &&
            adj >= cfg.morningPanic && adj < cfg.morningPanicUntil
        val eveningNeed = !st.eveningDone && !st.eveningSilenced &&
            adj >= cfg.eveningPanic && adj < cfg.eveningPanicUntil
        val needPanic = cfg.watchEnabled && (morningNeed || eveningNeed) && !snoozed

        if (needPanic) {
            panic.start(scope)
        } else {
            panic.stop()
        }

        updateNotifications(cfg, st, adj, needPanic, morningNeed, eveningNeed, snoozed)
    }

    private fun updateNotifications(
        cfg: Config,
        st: DayState,
        adj: Int,
        needPanic: Boolean,
        morningNeed: Boolean,
        eveningNeed: Boolean,
        snoozed: Boolean,
    ) {
        val title: String
        val text: String
        when {
            !cfg.watchEnabled -> {
                title = "打卡守护已暂停"
                text = "点击打开应用可重新开启"
            }
            !OemCompat.hasNotificationAccess(this) -> {
                title = "需要通知使用权"
                text = "通知监听未开启，无法识别云之家打卡，请打开应用重新授权"
            }
            st.morningDone && st.eveningDone -> {
                title = "今日打卡已完成"
                text = "上班 ${st.morningTime} · 下班 ${st.eveningTime}"
            }
            needPanic -> {
                if (morningNeed) {
                    title = "还没检测到上班打卡"
                    text = "上班打卡时间 ${TimeUtil.fmt(cfg.morningStart)}-${TimeUtil.fmt(cfg.morningEnd)}，打卡后会自动停止提醒"
                } else {
                    title = "还没检测到下班打卡"
                    text = "下班打卡时间 ${TimeUtil.fmt(cfg.eveningStart)}-${TimeUtil.fmt(cfg.eveningEnd)}，打卡后会自动停止提醒"
                }
            }
            snoozed && (morningNeed || eveningNeed) -> {
                title = if (morningNeed) "上班打卡稍后提醒中" else "下班打卡稍后提醒中"
                text = "已暂停响铃，将在 ${snoozeClock(st.snoozeUntil)} 继续提醒"
            }
            st.morningDone -> {
                title = "今日上班已打卡 ${st.morningTime}"
                text = if (adj < cfg.eveningStart) {
                    "下班打卡 ${TimeUtil.fmt(cfg.eveningStart)} 开始监测"
                } else {
                    "下班打卡监测中（${TimeUtil.fmt(cfg.eveningStart)}-${TimeUtil.fmt(cfg.eveningEnd)}）"
                }
            }
            adj >= cfg.morningPanic && adj < cfg.morningPanicUntil && st.morningSilenced -> {
                title = "打卡守护中"
                text = "上班提醒已被手动停止，今天不再响铃"
            }
            adj < cfg.morningStart -> {
                title = "打卡守护中"
                text = "上班打卡 ${TimeUtil.fmt(cfg.morningStart)} 开始监测"
            }
            adj < cfg.morningPanic -> {
                title = "打卡守护中"
                text = "正在监测上班打卡，截止 ${TimeUtil.fmt(cfg.morningEnd)}"
            }
            else -> {
                title = "今日上班未打卡"
                text = "提醒已于 ${TimeUtil.fmtWithNextDay(cfg.morningPanicUntil)} 结束"
            }
        }

        updateServiceNotification(title, text)

        val nm = NotificationManagerCompat.from(this)
        if (needPanic) {
            val pTitle = "还没打卡呢"
            val pText = if (morningNeed) {
                "现在是 ${TimeUtil.fmt(adj)}，还没检测到上班打卡，快去打卡吧"
            } else {
                "现在是 ${TimeUtil.fmt(adj)}，还没检测到下班打卡，快去打卡吧"
            }
            try {
                nm.notify(Notifier.ID_PANIC, Notifier.panic(this, pTitle, pText, morningNeed))
            } catch (_: SecurityException) {
            }
        } else {
            try {
                nm.cancel(Notifier.ID_PANIC)
            } catch (_: Exception) {
            }
        }
    }

    private fun updateServiceNotification(title: String, text: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            nm.notify(Notifier.ID_STATUS, Notifier.status(this, title, text))
        } catch (e: Exception) {
            Log.w(TAG, "update notification failed", e)
        }
    }

    // ---------- 状态维护 ----------

    private fun ensureToday(store: StateStore, cfg: Config): DayState {
        val bDate = TimeUtil.businessDate(LocalDateTime.now(), cfg.morningStart).toString()
        var st = store.load()
        if (st.date != bDate) {
            st = DayState(date = bDate)
            store.save(st)
        }
        return st
    }

    private fun silence(morning: Boolean) {
        val cfg = ConfigStore.get(this).load()
        val store = StateStore(this)
        var st = ensureToday(store, cfg)
        st = if (morning) st.copy(morningSilenced = true) else st.copy(eveningSilenced = true)
        store.save(st)
    }

    private fun snooze(minutes: Int) {
        val cfg = ConfigStore.get(this).load()
        val store = StateStore(this)
        var st = ensureToday(store, cfg)
        st = st.copy(snoozeUntil = System.currentTimeMillis() + minutes * 60_000L)
        store.save(st)
    }

    private fun snoozeClock(until: Long): String {
        return try {
            val t = Instant.ofEpochMilli(until).atZone(ZoneId.systemDefault()).toLocalTime()
            "%02d:%02d".format(t.hour, t.minute)
        } catch (_: Exception) {
            "--:--"
        }
    }

    private fun shutdown() {
        try {
            panic.stop()
        } catch (_: Exception) {
        }
        try {
            AlarmScheduler.cancelAll(this)
        } catch (_: Exception) {
        }
        try {
            NotificationManagerCompat.from(this).cancel(Notifier.ID_PANIC)
        } catch (_: Exception) {
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
