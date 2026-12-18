package com.warmguard.checkin.service

import android.media.AudioManager
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.Slot
import com.warmguard.checkin.util.TimeUtil
import java.time.Instant
import java.time.ZoneId

enum class ReminderChoice(val label: String) {
    STOP("我马上去打"),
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

/** 只在本次弹窗存续期间保留音量、按键计数和静音状态。 */
data class AlertSession(
    val reminder: Reminder,
    val mode: AlertMode,
    val volume: Int,
    val muted: Boolean = false,
    private val presses: Int = 0,
    private val firstPress: Long = 0L,
) {
    fun volumeKey(down: Boolean, time: Long, repeat: Boolean): AlertSession {
        if (muted) return this
        val level = (volume + if (down) -10 else 10).coerceIn(0, 100)
        if (!down) return copy(volume = level, presses = 0)
        if (repeat) return copy(volume = level)
        if (presses == 0 || time - firstPress !in 0L..2000L) {
            return copy(volume = level, presses = 1, firstPress = time)
        }
        return copy(volume = level, presses = presses + 1, muted = presses == 2)
    }
}

/** 操作只对发出提醒的业务日和时段生效。 */
data class Reminder(val date: String, val slot: Slot) {
    fun session(cfg: Config, state: DayState, mode: AlertMode) =
        AlertSession(this, mode, cfg.volumePercent.coerceIn(0, 100),
            muted = state.date == date && state.mutedSlot == slot)

    fun respond(cfg: Config, state: DayState, choice: ReminderChoice, now: Long): DayState {
        if (current(cfg, state, now) != this) return state
        return when (choice) {
            ReminderChoice.STOP -> if (slot == Slot.MORNING) {
                state.copy(morningSilenced = true, snoozeUntil = 0L, mutedSlot = null)
            } else {
                state.copy(eveningSilenced = true, snoozeUntil = 0L, mutedSlot = null)
            }
            ReminderChoice.SNOOZE -> state.copy(snoozeUntil = now + 5 * 60_000L, mutedSlot = null)
        }
    }

    companion object {
        fun current(cfg: Config, state: DayState, now: Long = System.currentTimeMillis()): Reminder? {
            if (!cfg.watchEnabled || state.snoozeUntil > now) return null
            val local = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDateTime()
            if (state.date != TimeUtil.businessDate(local, cfg.morningStart).toString()) return null
            val minute = TimeUtil.businessMinutes(local.toLocalTime(), cfg.morningStart)
            return when {
                !state.morningDone && !state.morningSilenced &&
                    minute in cfg.morningPanic until cfg.morningPanicUntil -> Reminder(state.date, Slot.MORNING)
                !state.eveningDone && !state.eveningSilenced &&
                    minute in cfg.eveningPanic until cfg.eveningPanicUntil -> Reminder(state.date, Slot.EVENING)
                else -> null
            }
        }
    }
}
