package com.warmguard.checkin.service

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.RecordStore
import com.warmguard.checkin.data.Slot
import com.warmguard.checkin.data.StateStore
import com.warmguard.checkin.util.Notifier
import com.warmguard.checkin.util.OemCompat
import com.warmguard.checkin.util.TimeUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
        private const val ACTION_RESPOND = "com.warmguard.checkin.ACTION_RESPOND"
        internal const val ACTION_TEST = "com.warmguard.checkin.ACTION_TEST"
        const val ACTION_ALARM_CHECK = "com.warmguard.checkin.ACTION_ALARM_CHECK"
        const val EXTRA_ALARM_TYPE = "alarm_type"

        private const val ACTION_VOLUME = "com.warmguard.checkin.ACTION_VOLUME"
        private val currentReminder = MutableStateFlow<AlertSession?>(null)
        val reminder = currentReminder.asStateFlow()

        fun testReminder(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, GuardService::class.java).setAction(ACTION_TEST))
            } catch (e: Exception) {
                Log.w(TAG, "test reminder failed", e)
                Toast.makeText(ctx, "无法启动测试，请打开应用后重试", Toast.LENGTH_SHORT).show()
            }
        }

        fun volumeKey(ctx: Context, down: Boolean, time: Long, repeat: Boolean) {
            ctx.startService(Intent(ctx, GuardService::class.java).setAction(ACTION_VOLUME)
                .putExtra("down", down).putExtra("time", time).putExtra("repeat", repeat))
        }

        fun responseIntent(ctx: Context, reminder: Reminder, choice: ReminderChoice) =
            Intent(ctx, GuardService::class.java)
                .setAction(ACTION_RESPOND)
                .putExtra("date", reminder.date)
                .putExtra("slot", reminder.slot.name)
                .putExtra("choice", choice.name)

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
    private val reminderWindow = ReminderWindow(this, scope)
    private val handler = Handler(Looper.getMainLooper())
    private val endTest = Runnable { finishTest() }
    private val endFollowUp = Runnable { evaluateAndSchedule() }
    private val modeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val session = currentReminder.value ?: return
            setSession(session.copy(mode = session.reminder.outputMode(systemMode())))
        }
    }

    private fun systemMode() = AlertMode.from(getSystemService(AudioManager::class.java).ringerMode)

    private fun setSession(session: AlertSession?) {
        if (session?.reminder?.isTest != true) handler.removeCallbacks(endTest)
        currentReminder.value = session
        panic.update(scope, session)
    }

    private fun startTest() {
        val cfg = ConfigStore.get(this).load()
        val state = StateStore(this).load()
        AlarmScheduler.cancelTest(this)
        if (Reminder.current(cfg, state) != null) {
            Toast.makeText(this, "当前有真实打卡提醒，请先处理后再测试", Toast.LENGTH_SHORT).show()
            evaluateAndSchedule()
            return
        }
        val test = Reminder.test()
        handler.removeCallbacks(endTest)
        handler.postDelayed(endTest, Reminder.TEST_MS)
        setSession(test.session(cfg, DayState(), systemMode()))
        updateNotifications(cfg, state, 0, test)
    }

    private fun finishTest(response: Intent? = null) {
        val test = currentReminder.value?.reminder
        if (test == null || !test.isTest) return
        if (response != null && response.getStringExtra("date") != test.date) return
        if (response?.getStringExtra("choice") == ReminderChoice.SNOOZE.name) {
            AlarmScheduler.scheduleTest(this)
            Toast.makeText(this, "5 分钟后再次测试", Toast.LENGTH_SHORT).show()
        }
        setSession(null)
        if (ConfigStore.get(this).load().watchEnabled) evaluateAndSchedule() else shutdown()
    }

    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannels(this)
        panic = PanicController(this) { cfg ->
            currentReminder.value?.let { session -> setSession(session.nextRound(cfg)) }
        }
        ContextCompat.registerReceiver(this, modeReceiver, IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED)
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
            ACTION_TEST -> startTest()
            ACTION_RESPOND -> if (intent.getStringExtra("slot") == Slot.OTHER.name) {
                finishTest(intent)
            } else {
                evaluateAndSchedule(intent)
            }
            ACTION_VOLUME -> currentReminder.value?.let { session ->
                val next = session.volumeKey(
                    intent.getBooleanExtra("down", false),
                    intent.getLongExtra("time", 0L),
                    intent.getBooleanExtra("repeat", false),
                )
                setSession(next)
                if (next.muted != session.muted && !session.reminder.isTest) {
                    val store = StateStore(this)
                    val st = store.load()
                    if (Reminder.current(ConfigStore.get(this).load(), st) == session.reminder) {
                        store.save(st.copy(mutedSlot = if (next.muted) session.reminder.slot else null))
                    }
                }
            }
            else -> {
                ListenerRecovery.ensure(this, retryFailed = intent?.action == ACTION_ALARM_CHECK)
                evaluateAndSchedule()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        reminderWindow.dismiss()
        handler.removeCallbacks(endFollowUp)
        handler.removeCallbacks(endTest)
        unregisterReceiver(modeReceiver)
        currentReminder.value = null
        try {
            panic.stop()
        } catch (_: Exception) {
        }
        scope.cancel()
        super.onDestroy()
    }

    // ---------- 事件评估 ----------

    private fun evaluateAndSchedule(response: Intent? = null) {
        val cfg = ConfigStore.get(this).load()
        RecordStore(this).repairLegacyClear(cfg)
        val store = StateStore(this)
        val original = ensureToday(store, cfg)
        val now = System.currentTimeMillis()
        var st = Reminder.advance(cfg, original, now)
        if (response != null) {
            val active = Reminder.current(cfg, st, now)
            val choice = ReminderChoice.entries.find { it.name == response.getStringExtra("choice") }
            if (active != null && choice != null && active.date == response.getStringExtra("date") &&
                active.slot.name == response.getStringExtra("slot")
            ) {
                st = active.respond(cfg, st, choice, now)
            }
        }
        if (st.mutedSlot != null && st.mutedSlot != Reminder.current(cfg, st, now)?.slot) {
            st = st.copy(mutedSlot = null)
        }
        if (st != original) store.save(st)
        handler.removeCallbacks(endFollowUp)
        if (st.followUpUntil > now) {
            handler.postDelayed(endFollowUp, st.followUpUntil - now)
        }
        evaluate(cfg, st)
        if (cfg.watchEnabled) {
            AlarmScheduler.scheduleAll(this, cfg, st)
        } else {
            AlarmScheduler.cancelAll(this)
        }
    }

    private fun evaluate(cfg: Config, st: DayState) {
        val now = LocalDateTime.now()
        val adj = TimeUtil.businessMinutes(now.toLocalTime(), cfg.morningStart)
        val active = Reminder.current(cfg, st)
        val previous = currentReminder.value
        // 普通刷新不打断测试，真实提醒到点则立即接管弹窗和播放器。
        if (previous?.reminder?.isTest == true && active == null) return
        setSession(active?.let {
            if (previous?.reminder == it && previous.muted == (st.mutedSlot == it.slot)) {
                previous.copy(mode = it.outputMode(systemMode()))
            } else it.session(cfg, st, systemMode())
        })

        updateNotifications(cfg, st, adj, active)
    }

    private fun updateNotifications(
        cfg: Config,
        st: DayState,
        adj: Int,
        active: Reminder?,
    ) {
        val title: String
        val text: String
        when {
            active?.isTest == true -> {
                title = "正在测试打卡提醒"
                text = "测试不会更改打卡记录或今日状态"
            }
            !cfg.watchEnabled -> {
                title = "打卡守护已暂停"
                text = "点击打开应用可重新开启"
            }
            active != null -> {
                title = "还没检测到${active.slot.label}打卡"
                text = if (active.followUp) "本时段后续提醒不响铃，打卡后自动停止"
                    else "选择“我马上去打”打开云之家"
            }
            st.followUpSlot != null -> {
                title = "等待${st.followUpSlot.label}打卡确认"
                text = if (Reminder.scheduleSnooze(cfg, st, System.currentTimeMillis()))
                    "未检测到打卡时，${snoozeClock(st.snoozeUntil)} 再提醒，不响铃"
                    else "本时段将在 5 分钟内结束，不再追加提醒"
            }
            st.snoozeUntil > System.currentTimeMillis() -> {
                title = "打卡提醒已暂停"
                text = "若仍未打卡，将在 ${snoozeClock(st.snoozeUntil)} 再次提醒"
            }
            !OemCompat.hasNotificationAccess(this) -> {
                title = "需要通知使用权"
                text = "通知监听未开启，无法识别云之家打卡，请打开应用重新授权"
            }
            !CheckInNotificationListener.connected -> {
                title = "通知使用权已开启"
                text = if (ListenerRecovery.failed) "监听暂未连接，请在应用设置中重试" else "正在连接通知监听服务"
            }
            st.morningDone && st.eveningDone -> {
                title = "今日打卡已完成"
                text = "上班 ${st.morningTime} · 下班 ${st.eveningTime}"
            }
            st.morningDone -> {
                title = "今日上班已打卡 ${st.morningTime}"
                text = if (adj < cfg.eveningStart) {
                    "下班打卡 ${TimeUtil.fmt(cfg.eveningStart)} 开始监测"
                } else {
                    "下班打卡监测中（${TimeUtil.fmt(cfg.eveningStart)}-${TimeUtil.fmt(cfg.eveningEnd)}）"
                }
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
        if (active != null) {
            try {
                nm.notify(Notifier.ID_PANIC, Notifier.panic(this, active))
            } catch (_: SecurityException) {
            }
        } else {
            try {
                nm.cancel(Notifier.ID_PANIC)
            } catch (_: Exception) {
            }
        }
        if (active != null) reminderWindow.show(active, if (active.followUp) st.followUpUntil else 0L)
        else reminderWindow.dismiss()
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

    private fun snoozeClock(until: Long): String {
        return try {
            val t = Instant.ofEpochMilli(until).atZone(ZoneId.systemDefault()).toLocalTime()
            "%02d:%02d".format(t.hour, t.minute)
        } catch (_: Exception) {
            "--:--"
        }
    }

    private fun shutdown() {
        reminderWindow.dismiss()
        ListenerRecovery.cancel()
        Notifier.cancelWarn(this)
        handler.removeCallbacks(endFollowUp)
        handler.removeCallbacks(endTest)
        currentReminder.value = null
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
