package com.warmguard.checkin.service

import android.media.AudioManager
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.Slot
import com.warmguard.checkin.util.TimeUtil
import java.time.Instant
import java.time.ZoneId

enum class ReminderChoice(val label: String) {
    GO("我马上去打"),
    SNOOZE("5分钟后通知我"),
}

enum class AlertMode(val label: String) {
    QUIET("静音模式 · 仅弹窗"),
    VIBRATE("振动模式 · 弹窗和振动"),
    RING("铃声模式 · 响铃和振动");

    companion object {
        fun from(ringerMode: Int) = when (ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> RING
            AudioManager.RINGER_MODE_VIBRATE -> VIBRATE
            else -> QUIET
        }
    }
}

/** 音量只对本轮响铃生效，三击静音持续到本次提醒结束或主动恢复。 */
data class AlertSession(
    val reminder: Reminder,
    val mode: AlertMode,
    val volume: Int,
    val muted: Boolean = false,
    private val presses: Int = 0,
    private val firstPress: Long = 0L,
) {
    val canRaiseAlarm get() = mode == AlertMode.RING && !muted && !reminder.followUp && volume == 100

    fun volumeKey(down: Boolean, time: Long, repeat: Boolean): AlertSession {
        if (muted && down) return this
        val level = (volume + if (down) -10 else 10).coerceIn(0, 100)
        if (!down) return copy(volume = level, muted = false, presses = 0, firstPress = 0L)
        if (repeat) return copy(volume = level)
        if (presses == 0 || time - firstPress !in 0L..2000L) {
            return copy(volume = level, presses = 1, firstPress = time)
        }
        return copy(volume = level, presses = presses + 1, muted = presses == 2)
    }

    fun nextRound(cfg: Config): AlertSession =
        if (muted || mode != AlertMode.RING) this else copy(volume = cfg.volumePercent.coerceIn(0, 100))
}

/** 操作只对发出提醒的业务日和时段生效。 */
data class Reminder(val date: String, val slot: Slot, val followUp: Boolean = false) {
    // 正式提醒只会产生上班、下班两种时段。测试独立于业务日和真实打卡状态。
    val isTest get() = slot == Slot.OTHER
    val title get() = when {
        isTest -> "测试提醒"
        followUp -> "还没检测到${slot.label}打卡"
        else -> "${slot.label}打卡提醒"
    }

    fun outputMode(system: AlertMode) =
        if (followUp && system == AlertMode.RING) AlertMode.VIBRATE else system

    fun session(cfg: Config, state: DayState, mode: AlertMode) =
        AlertSession(this, outputMode(mode), cfg.volumePercent.coerceIn(0, 100),
            muted = state.date == date && state.mutedSlot == slot)

    fun respond(cfg: Config, state: DayState, choice: ReminderChoice, now: Long): DayState {
        if (current(cfg, state, now) != this) return state
        return state.clearReminder().copy(
            snoozeUntil = now + SNOOZE_MS,
            followUpSlot = if (choice == ReminderChoice.GO || followUp) slot else null,
        )
    }

    companion object {
        const val SNOOZE_MS = 5 * 60_000L
        const val TEST_MS = 30_000L
        fun test() = Reminder("test-${System.currentTimeMillis()}", Slot.OTHER)

        private fun dueSlot(cfg: Config, state: DayState, now: Long): Slot? {
            if (!cfg.watchEnabled) return null
            val local = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDateTime()
            if (state.date != TimeUtil.businessDate(local, cfg.morningStart).toString()) return null
            val minute = TimeUtil.businessMinutes(local.toLocalTime(), cfg.morningStart)
            return when {
                !state.morningDone && minute in cfg.morningPanic until cfg.morningPanicUntil -> Slot.MORNING
                !state.eveningDone && minute in cfg.eveningPanic until cfg.eveningPanicUntil -> Slot.EVENING
                else -> null
            }
        }

        fun current(cfg: Config, state: DayState, now: Long = System.currentTimeMillis()): Reminder? {
            val slot = dueSlot(cfg, state, now) ?: return null
            val follow = state.followUpSlot == slot
            if (state.snoozeUntil > now && (state.followUpSlot == null || follow && state.followUpUntil <= now)) {
                return null
            }
            return Reminder(state.date, slot, follow)
        }

        /** 到点先保存本轮结束时间和下一轮闹钟，进程重建或刷新不会延长本轮。 */
        fun advance(cfg: Config, state: DayState, now: Long): DayState {
            val slot = dueSlot(cfg, state, now)
            if (state.followUpSlot != null && state.followUpSlot != slot) return state.clearReminder()
            if ((slot == Slot.MORNING && state.morningSilenced) ||
                (slot == Slot.EVENING && state.eveningSilenced)
            ) {
                return state.copy(morningSilenced = false, eveningSilenced = false,
                    followUpSlot = slot, snoozeUntil = now + SNOOZE_MS)
            }
            if (state.followUpSlot != null) {
                return when {
                    state.snoozeUntil <= now -> state.copy(
                        followUpUntil = now + cfg.ringDurationSec.coerceIn(3, 60) * 1000L,
                        snoozeUntil = now + SNOOZE_MS, mutedSlot = null,
                    )
                    state.followUpUntil in 1L..now -> state.copy(followUpUntil = 0L, mutedSlot = null)
                    else -> state
                }
            }
            return if (state.snoozeUntil in 1L..now) state.copy(snoozeUntil = 0L) else state
        }

        fun scheduleSnooze(cfg: Config, state: DayState, now: Long): Boolean =
            state.snoozeUntil > now &&
                (state.followUpSlot == null || dueSlot(cfg, state, state.snoozeUntil) == state.followUpSlot)
    }
}
