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

    @Test fun goWaitsFiveMinutesAndRepeatsWithoutSoundEvenWhenIgnored() {
        var waiting = morning.respond(cfg, state, ReminderChoice.GO, now)
        assertEquals(state.copy(followUpSlot = Slot.MORNING, snoozeUntil = now + 300_000), waiting)
        for (cycle in 1..3) {
            val due = now + cycle * 300_000L
            assertNull(Reminder.current(cfg, waiting, due - 1))
            waiting = Reminder.advance(cfg, waiting, due)
            val follow = requireNotNull(Reminder.current(cfg, waiting, due))
            assertTrue(follow.followUp)
            assertEquals(AlertMode.VIBRATE, follow.session(cfg, waiting, AlertMode.RING).mode)
            assertEquals(AlertMode.VIBRATE, follow.outputMode(AlertMode.VIBRATE))
            assertEquals(AlertMode.QUIET, follow.outputMode(AlertMode.QUIET))
            assertEquals(due + 300_000, waiting.snoozeUntil)
            assertEquals(waiting, Reminder.advance(cfg, waiting, due + 1))
            waiting = Reminder.advance(cfg, waiting, waiting.followUpUntil)
            assertNull(Reminder.current(cfg, waiting, due + 60_000))
        }
        assertEquals(evening, Reminder.current(cfg, waiting, at("2026-12-18T23:31")))
    }

    @Test fun noFollowUpAfterCheckInOrWindowEnd() {
        val wait = morning.respond(cfg, state, ReminderChoice.GO, now)
        val done = wait.checkedIn(Slot.MORNING, "08:15")
        assertNull(done.followUpSlot)
        assertFalse(Reminder.scheduleSnooze(cfg, done, now))
        assertNull(Reminder.current(cfg, done, now + 300_000))
        assertEquals(Slot.MORNING, wait.checkedIn(Slot.EVENING, "18:01").followUpSlot)
        val late = at("2026-12-18T11:59")
        val last = morning.respond(cfg, state, ReminderChoice.GO, late)
        assertFalse(Reminder.scheduleSnooze(cfg, last, late))
        assertEquals(state, Reminder.advance(cfg, last, late + 60_000))
    }

    @Test fun bothButtonsPreserveQuietFollowUps() {
        val due = now + 300_000
        val waiting = morning.respond(cfg, state, ReminderChoice.GO, now)
        val visible = Reminder.advance(cfg, waiting, due)
        val popup = requireNotNull(Reminder.current(cfg, visible, due))
        for (choice in ReminderChoice.entries) {
            val paused = popup.respond(cfg, visible, choice, due + 2000)
            assertEquals(due + 302_000, paused.snoozeUntil)
            assertNull(Reminder.current(cfg, paused, due + 3000))
            assertEquals(popup, Reminder.current(cfg, paused, due + 302_000))
        }
        assertEquals(waiting, Reminder.advance(cfg, state.copy(morningSilenced = true), now))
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
        assertEquals(state, morning.respond(cfg, state, ReminderChoice.GO, late))
        val next = DayState(date = "2026-12-19")
        assertEquals(next, morning.respond(cfg, next, ReminderChoice.GO, at("2026-12-19T08:13")))
        val wait = evening.respond(cfg, state, ReminderChoice.GO, late)
        assertEquals(evening.copy(followUp = true), Reminder.current(cfg, wait, late + 300_000))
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
        assertNull(morning.respond(cfg, silent, ReminderChoice.GO, now).mutedSlot)
    }

    @Test fun onlyUnmutedNormalRingingAtFullGainCanRaiseSystemAlarm() {
        val full = session.copy(volume = 100)
        assertTrue(full.canRaiseAlarm)
        assertFalse(session.canRaiseAlarm)
        assertFalse(full.copy(mode = AlertMode.QUIET).canRaiseAlarm)
        assertFalse(full.copy(mode = AlertMode.VIBRATE).canRaiseAlarm)
        assertFalse(full.copy(muted = true).canRaiseAlarm)
        assertFalse(full.copy(reminder = morning.copy(followUp = true)).canRaiseAlarm)
    }

    @Test fun nextRoundUsesInitialSettingAndTripleMuteCanBeUndone() {
        val settings = cfg.copy(volumePercent = 75)
        val lower = session.volumeKey(true, 1, false)
        assertEquals(75, lower.nextRound(settings).volume)
        val muted = lower.volumeKey(true, 2, false).volumeKey(true, 3, false)
        assertTrue(muted.nextRound(settings).muted)
        val resumed = muted.volumeKey(false, 4, false)
        assertFalse(resumed.muted)
        assertFalse(resumed.volumeKey(true, 5, false).muted)
        assertEquals(75, resumed.nextRound(settings).volume)
    }

    @Test fun holdingVolumeDownAdjustsVolumeWithoutMuting() {
        val held = (1L..10L).fold(session) { s, t -> s.volumeKey(true, t, t > 1) }
        assertEquals(0, held.volume)
        assertFalse(held.muted)
    }
}
