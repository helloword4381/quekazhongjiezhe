package com.warmguard.checkin

import android.media.AudioManager
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.Slot
import com.warmguard.checkin.service.AlertMode
import com.warmguard.checkin.service.AlertSession
import com.warmguard.checkin.service.Reminder
import com.warmguard.checkin.service.ReminderChoice
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReminderTest {
    private val cfg = Config()
    private val state = DayState(date = "2026-12-18")
    private val morning = Reminder(state.date, Slot.MORNING)
    private val evening = Reminder(state.date, Slot.EVENING)
    private fun at(time: String) = LocalDateTime.parse(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val now = at("2026-12-18T08:12:30")
    private val session = AlertSession(morning, AlertMode.RING, 80)

    @Test fun stopSilencesOnlyThisSlotWithoutRecordingCheckIn() {
        val stopped = morning.respond(cfg, state, ReminderChoice.STOP, now)
        assertEquals(state.copy(morningSilenced = true), stopped)
        assertNull(Reminder.current(cfg, stopped, now + 60_000))
        assertEquals(evening, Reminder.current(cfg, stopped, at("2026-12-18T23:31")))
    }

    @Test fun snoozeResumesAfterExactlyFiveMinutesAndCanRepeat() {
        val paused = morning.respond(cfg, state, ReminderChoice.SNOOZE, now)
        assertNull(Reminder.current(cfg, paused, now + 299_999))
        assertEquals(morning, Reminder.current(cfg, paused, now + 300_000))
        val second = morning.respond(cfg, paused, ReminderChoice.SNOOZE, now + 300_000)
        assertEquals(now + 600_000, second.snoozeUntil)
        assertEquals(paused, morning.respond(cfg, paused, ReminderChoice.SNOOZE, now + 1000))
    }

    @Test fun checkInOrEndOfWindowPreventsReAlert() {
        val paused = morning.respond(cfg, state, ReminderChoice.SNOOZE, now)
        assertNull(Reminder.current(cfg, paused.copy(morningDone = true), now + 300_000))
        assertNull(Reminder.current(cfg.copy(watchEnabled = false), paused, now + 300_000))
        val late = at("2026-12-18T11:59")
        val last = morning.respond(cfg, state, ReminderChoice.SNOOZE, late)
        assertNull(Reminder.current(cfg, last, late + 300_000))
    }

    @Test fun midnightKeepsEveningAndRejectsStaleButtons() {
        val late = at("2026-12-18T23:59")
        val paused = evening.respond(cfg, state, ReminderChoice.SNOOZE, late)
        assertEquals(evening, Reminder.current(cfg, paused, late + 300_000))
        assertEquals(state, morning.respond(cfg, state, ReminderChoice.STOP, late))
        val next = DayState(date = "2026-12-19")
        assertEquals(next, morning.respond(cfg, next, ReminderChoice.STOP, at("2026-12-19T08:13")))
        assertEquals(state.copy(eveningSilenced = true),
            evening.respond(cfg, state, ReminderChoice.STOP, late + 300_000))
    }

    @Test fun ringerModesMapToExpectedOutputs() {
        assertEquals(AlertMode.QUIET, AlertMode.from(AudioManager.RINGER_MODE_SILENT))
        assertEquals(AlertMode.VIBRATE, AlertMode.from(AudioManager.RINGER_MODE_VIBRATE))
        assertEquals(AlertMode.RING, AlertMode.from(AudioManager.RINGER_MODE_NORMAL))
    }

    @Test fun triplePressMutesOnlyThisSessionEvenAtZeroVolume() {
        val lower = session.volumeKey(true, 100, false)
        assertEquals(70, lower.volume)
        assertEquals(80, lower.volumeKey(false, 120, false).volume)
        val twice = lower.volumeKey(true, 300, false)
        assertFalse(twice.muted)
        assertTrue(twice.volumeKey(true, 600, false).muted)
        assertFalse(twice.volumeKey(true, 2200, false).muted)
        assertFalse(twice.volumeKey(false, 350, false).volumeKey(true, 400, false).muted)
        assertFalse(session.muted)
        val zero = session.copy(volume = 0)
        assertTrue((1L..3L).fold(zero) { s, t -> s.volumeKey(true, t, false) }.muted)
    }

    @Test fun muteSurvivesServiceRestartButDoesNotCarryToNextReminder() {
        val silent = state.copy(mutedSlot = Slot.MORNING)
        assertTrue(morning.session(cfg, silent, AlertMode.RING).muted)
        assertFalse(evening.session(cfg, silent, AlertMode.RING).muted)
        val paused = morning.respond(cfg, silent, ReminderChoice.SNOOZE, now)
        assertFalse(morning.session(cfg, paused, AlertMode.RING).muted)
        assertNull(morning.respond(cfg, silent, ReminderChoice.STOP, now).mutedSlot)
    }

    @Test fun holdingVolumeDownAdjustsVolumeWithoutMuting() {
        val held = (1L..10L).fold(session) { s, t -> s.volumeKey(true, t, t > 1) }
        assertEquals(0, held.volume)
        assertFalse(held.muted)
    }
}
