package com.warmguard.checkin.data

/** 打卡时段分类 */
enum class Slot(val label: String) {
    MORNING("上班"),
    EVENING("下班"),
    OTHER("其他")
}

object SoundMode {
    const val ALARM = "ALARM"
    const val RINGTONE = "RINGTONE"
    const val BEEP = "BEEP"
}

/**
 * 所有时间字段单位均为“当天分钟数”（0..1439）。
 * 大于 1440 的表示“次日”，例如 1560 = 次日 02:00。
 */
data class Config(
    // 监控范围
    val watchPackages: Set<String> = setOf("com.kdweibo.client", "com.kingdee.eas.ttalk", "com.tencent.mm"),
    val keywords: Set<String> = setOf("打卡成功", "签到成功"),

    // 上午（上班）
    val morningStart: Int = 150,          // 02:30 开始监测
    val morningEnd: Int = 490,            // 08:10 截止
    val morningPanic: Int = 491,          // 08:11 开始提醒
    val morningPanicUntil: Int = 720,     // 12:00 停止提醒

    // 下午（下班）
    val eveningStart: Int = 1050,         // 17:30 开始监测
    val eveningEnd: Int = 1400,           // 23:20 截止
    val eveningPanic: Int = 1410,         // 23:30 开始提醒
    val eveningPanicUntil: Int = 1560,    // 次日 02:00 停止提醒

    // 提醒行为
    val checkIntervalSec: Int = 20,       // 旧版轮询间隔（保留字段兼容旧配置，已不再使用）
    val ringDurationSec: Int = 15,        // 每轮响铃时长
    val ringRestSec: Int = 5,             // 每轮静默间隔
    val soundMode: String = SoundMode.ALARM,
    val volumePercent: Int = 100,

    // 其他
    val cancelOriginal: Boolean = true,       // 清除云之家原通知
    val confirmNotification: Boolean = true,  // 记录后发确认通知
    val autoStart: Boolean = true,            // 开机自启
    val watchEnabled: Boolean = true,         // 总开关
)

data class DayState(
    val date: String = "",                    // 业务日期 yyyy-MM-dd
    val morningDone: Boolean = false,
    val morningTime: String? = null,
    val morningSilenced: Boolean = false,     // 兼容 1.3.5 及之前的停止标记
    val eveningDone: Boolean = false,
    val eveningTime: String? = null,
    val eveningSilenced: Boolean = false,
    val snoozeUntil: Long = 0L,               // 手动“稍后提醒”截止时间戳
    val mutedSlot: Slot? = null,              // 三连按只静音当前提醒，保留弹窗
    val followUpSlot: Slot? = null,           // 打开云之家后等待确认的时段
    val followUpUntil: Long = 0L,             // 本轮无声弹窗截止，snoozeUntil 为下一轮开始
) {
    fun clearReminder(): DayState = copy(
        snoozeUntil = 0L, mutedSlot = null, followUpSlot = null, followUpUntil = 0L,
    )

    fun checkedIn(slot: Slot, time: String): DayState {
        val updated = when (slot) {
            Slot.MORNING -> copy(morningDone = true, morningTime = time, morningSilenced = false)
            Slot.EVENING -> copy(eveningDone = true, eveningTime = time, eveningSilenced = false)
            Slot.OTHER -> return this
        }
        return if (followUpSlot == null || followUpSlot == slot) updated.clearReminder() else updated
    }
}

data class CheckInRecord(
    val id: Long,
    val businessDate: String,
    val slot: Slot,
    val timeText: String,        // HH:mm
    val secondText: String,      // HH:mm:ss
    val location: String,
    val receivedAt: Long,
    val packageName: String,
    val keyword: String,
    val rawText: String,
)

data class DebugNotice(
    val pkg: String,
    val title: String,
    val text: String,
    val at: Long,
    val result: String = "",
)
