package com.warmguard.checkin.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import com.warmguard.checkin.data.CheckInRecord
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.DebugNotice
import com.warmguard.checkin.data.NoticeDebugStore
import com.warmguard.checkin.data.RecordStore
import com.warmguard.checkin.data.Slot
import com.warmguard.checkin.data.StateStore
import com.warmguard.checkin.util.Notifier
import com.warmguard.checkin.util.OemCompat
import java.time.LocalDateTime

/**
 * 监听通知栏，识别云之家打卡成功通知：
 * 1. 解析打卡时间与地点并入库；
 * 2. 更新当日状态（上班/下班已打卡）；
 * 3. 清除云之家原始通知；
 * 4. 发送“已记录”确认通知，并让守护服务刷新常驻状态通知。
 */
class CheckInNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            handle(sbn)
        } catch (e: Exception) {
            Log.w(TAG, "handle notification error", e)
        }
    }

    private fun handle(sbn: StatusBarNotification, fromBackfill: Boolean = false) {
        val cfg = ConfigStore.get(this).load()
        if (!cfg.watchEnabled) return

        val pkg = sbn.packageName
        if (pkg == packageName) return

        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.joinToString("\n").orEmpty()
        // 兼容微信等 MessagingStyle 通知：正文可能在 EXTRA_MESSAGES 的消息列表里
        val messages = try {
            if (!extras.containsKey(Notification.EXTRA_MESSAGES)) {
                ""
            } else if (Build.VERSION.SDK_INT >= 30) {
                @Suppress("DEPRECATION")
                val arr = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(arr)
                    .joinToString("\n") { it.text.toString() }
            } else {
                NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(sbn.notification)
                    ?.messages.orEmpty().joinToString("\n") { it.text.toString() }
            }
        } catch (_: Exception) {
            ""
        }
        val sub = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        val expandedTitle = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString().orEmpty()
        val all = listOf(title, text, big, lines, messages, sub, expandedTitle)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n")
        val match = matchNotice(pkg, all, cfg)
        if (!fromBackfill) {
            val body = listOf(text, big, lines, messages, sub).firstOrNull { it.isNotBlank() }.orEmpty()
            val notice = DebugNotice(pkg, title.ifBlank { expandedTitle }, body, sbn.postTime, match.result)
            // 调试缓存异常不能阻断正常入库。
            runCatching { NoticeDebugStore.add(this, notice) }
                .onFailure { Log.w(TAG, "debug cache failed", it) }
        }
        val keyword = match.keyword ?: return

        // 解析打卡时刻
        val parsed = parseCheckTime(all)
        val now = LocalDateTime.now()
        val hour = parsed?.first ?: now.hour
        val minute = parsed?.second ?: now.minute
        val second = parsed?.third ?: now.second
        val timeText = "%02d:%02d".format(hour, minute)
        val secondText = "%02d:%02d:%02d".format(hour, minute, second)
        val location = parseLocation(all)

        val minutesOfDay = hour * 60 + minute
        val adj = if (minutesOfDay < cfg.morningStart) minutesOfDay + 1440 else minutesOfDay
        val bDate = if (minutesOfDay < cfg.morningStart) {
            now.toLocalDate().minusDays(1)
        } else {
            now.toLocalDate()
        }
        val slot = classify(adj, cfg)

        val records = RecordStore(this)
        if (records.wasCleared(sbn.postTime)) return

        // 去重：同一业务日、同一秒、同一时段只记录一次
        val duplicate = records.all().any {
            it.businessDate == bDate.toString() && it.secondText == secondText && it.slot == slot
        }
        if (duplicate) {
            cancelOrigin(sbn, cfg)
            GuardService.refresh(this)
            return
        }

        records.add(
            CheckInRecord(
                id = System.currentTimeMillis(),
                businessDate = bDate.toString(),
                slot = slot,
                timeText = timeText,
                secondText = secondText,
                location = location,
                receivedAt = System.currentTimeMillis(),
                packageName = pkg,
                keyword = keyword,
                rawText = all,
            )
        )

        // 更新当日状态
        val store = StateStore(this)
        var st = store.load()
        if (st.date != bDate.toString()) st = DayState(date = bDate.toString())
        st = when (slot) {
            Slot.MORNING -> if (st.morningDone) st else st.copy(
                morningDone = true,
                morningTime = timeText,
                morningSilenced = false,
            )
            Slot.EVENING -> if (st.eveningDone) st else st.copy(
                eveningDone = true,
                eveningTime = timeText,
                eveningSilenced = false,
            )
            Slot.OTHER -> st
        }
        // 对应时段的打卡已记录：清除“稍后提醒”倒计时，立即解除警报
        if (slot != Slot.OTHER) st = st.copy(snoozeUntil = 0L)
        store.save(st)

        // 事件通知：立刻停止响铃、更新状态栏并重排下一次定时任务
        GuardService.refresh(this)

        cancelOrigin(sbn, cfg)

        if (cfg.confirmNotification && slot != Slot.OTHER) {
            val body = if (location.isNotBlank()) "打卡地点：$location" else "打卡时间：$secondText"
            Notifier.record(
                this,
                "已记录 · 今日${slot.label}已打卡 $timeText",
                body
            )
        }
    }

    private val retryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val retryBackfill = Runnable {
        try {
            backfillActive()
            GuardService.refresh(this)
        } catch (_: Exception) {
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        try {
            Notifier.cancelWarn(this)
            // 先安装后补授权 / 先打卡后开启守护：检查状态栏里仍存在的云之家打卡通知并补记录
            backfillActive()
            GuardService.refresh(this)
            // 个别系统绑定初期 activeNotifications 尚未就绪，稍后再补扫一次（去重保证不会重复记录）
            retryHandler.removeCallbacks(retryBackfill)
            retryHandler.postDelayed(retryBackfill, 1500L)
        } catch (e: Exception) {
            Log.w(TAG, "onListenerConnected error: ${e.message}")
        }
    }

    override fun onDestroy() {
        connected = false
        retryHandler.removeCallbacks(retryBackfill)
        super.onDestroy()
    }

    /** 扫描通知栏中仍然存在的通知，识别其中尚未记录的打卡通知（如先打卡、后授权/安装） */
    private fun backfillActive() {
        val cfg = ConfigStore.get(this).load()
        if (!cfg.watchEnabled) return
        RecordStore(this).repairLegacyClear(cfg)
        val active = try {
            activeNotifications
        } catch (e: Exception) {
            Log.w(TAG, "read active notifications failed: ${e.message}")
            null
        } ?: return
        // 按发布时间从早到晚处理，确保去重与状态更新顺序正确
        active.sortedBy { it.postTime }.forEach { sbn ->
            try {
                handle(sbn, fromBackfill = true)
            } catch (e: Exception) {
                Log.w(TAG, "backfill notification error", e)
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        connected = false
        retryHandler.removeCallbacks(retryBackfill)
        try {
            if (ConfigStore.get(this).load().watchEnabled) {
                // 监听被系统解绑 / 权限被收回：提示用户重新授权，并恢复监听绑定
                Notifier.warn(
                    this,
                    "通知使用权已断开",
                    "打卡守护无法读取云之家打卡通知，点击打开应用重新开启通知使用权"
                )
                if (OemCompat.hasNotificationAccess(this)) reconnect(this)
                GuardService.refresh(this)
            }
        } catch (e: Exception) {
            Log.w(TAG, "onListenerDisconnected error: ${e.message}")
        }
    }

    private fun cancelOrigin(sbn: StatusBarNotification, cfg: Config) {
        if (!cfg.cancelOriginal) return
        // 微信/QQ 等聊天消息不清理，避免误删真实聊天；只清理打卡应用的原通知
        val pkg = sbn.packageName
        if (pkg == "com.tencent.mm" || pkg == "com.tencent.mobileqq") return
        try {
            cancelNotification(sbn.key)
        } catch (e: Exception) {
            Log.w(TAG, "cancel origin failed: ${e.message}")
        }
    }

    private fun classify(adj: Int, cfg: Config): Slot {
        if (adj >= cfg.morningStart && adj < cfg.morningPanicUntil) return Slot.MORNING
        if (adj >= cfg.eveningStart && adj < cfg.eveningPanicUntil) return Slot.EVENING
        return Slot.OTHER
    }

    /** 解析“打卡时间：03:31:36” */
    private fun parseCheckTime(text: String): Triple<Int, Int, Int>? {
        val r1 = Regex("(?:打卡|签到)时间\\s*[：:]\\s*(\\d{1,2})\\s*[：:]\\s*(\\d{2})(?:\\s*[：:]\\s*(\\d{2}))?")
        val m1 = r1.find(text)
        if (m1 != null) {
            val h = m1.groupValues[1].toIntOrNull()
            val mi = m1.groupValues[2].toIntOrNull()
            if (h != null && mi != null && h in 0..23 && mi in 0..59) {
                val s = m1.groupValues[3].toIntOrNull() ?: 0
                return Triple(h, mi, s.coerceIn(0, 59))
            }
        }
        val r2 = Regex("(\\d{1,2})[：:](\\d{2})[：:](\\d{2})")
        val m2 = r2.find(text)
        if (m2 != null) {
            val h = m2.groupValues[1].toIntOrNull()
            val mi = m2.groupValues[2].toIntOrNull()
            val s = m2.groupValues[3].toIntOrNull()
            if (h != null && mi != null && s != null && h in 0..23 && mi in 0..59) {
                return Triple(h, mi, s.coerceIn(0, 59))
            }
        }
        return null
    }

    /** 解析“打卡地点：xxx” */
    private fun parseLocation(text: String): String {
        val m = Regex("(?:打卡)?地点\\s*[：:]\\s*([^\\n]+)").find(text)
        return m?.groupValues?.get(1)?.trim().orEmpty()
    }

    companion object {
        private const val TAG = "CheckInListener"

        // 监听服务和 Activity 在同一进程中，连接状态随进程重置。
        @Volatile
        var connected = false
            private set

        fun reconnect(ctx: Context) {
            if (connected) return
            try {
                requestRebind(ComponentName(ctx, CheckInNotificationListener::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "requestRebind failed", e)
            }
        }
    }
}
