package com.warmguard.checkin

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Looper
import android.os.Process
import android.service.notification.StatusBarNotification
import android.view.KeyEvent
import com.warmguard.checkin.data.CheckInRecord
import com.warmguard.checkin.data.Config as GuardConfig
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.RecordStore
import com.warmguard.checkin.data.StateStore
import com.warmguard.checkin.data.Slot
import com.warmguard.checkin.service.AlarmScheduler
import com.warmguard.checkin.service.AlertMode
import com.warmguard.checkin.service.CheckInNotificationListener
import com.warmguard.checkin.service.GuardService
import com.warmguard.checkin.service.Reminder
import com.warmguard.checkin.service.ReminderChoice
import com.warmguard.checkin.util.Notifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Duration
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuardIntegrationTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val date get() = LocalDate.now().toString()
    private val cfg = GuardConfig(morningStart = 0, morningPanic = 0, morningPanicUntil = 1440)
    private val controller by lazy { Robolectric.buildService(GuardService::class.java) }
    private val service get() = controller.get()
    private val state get() = StateStore(app)
    private val records get() = RecordStore(app)
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    private val notification get() = shadowOf(app.getSystemService(NotificationManager::class.java))
        .getNotification(Notifier.ID_PANIC)

    @Before fun setup() {
        ConfigStore(app).save(cfg)
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_SILENT
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        controller.create()
    }

    @After fun destroy() { controller.destroy() }

    private fun send(action: String) {
        service.onStartCommand(Intent(app, GuardService::class.java).setAction(action), 0, 1)
    }

    private fun answer(choice: ReminderChoice) {
        val active = requireNotNull(GuardService.reminder.value).reminder
        service.onStartCommand(GuardService.responseIntent(app, active, choice), 0, 2)
    }

    private fun seedCheckIn(): DayState {
        records.add(CheckInRecord(1, date, Slot.MORNING, "08:00", "08:00:00", "", 1, "manual", "", ""))
        val saved = DayState(date, morningDone = true, morningTime = "08:00", eveningSilenced = true)
        state.save(saved)
        return saved
    }

    @Test fun dayStateSurvivesReload() {
        val state = DayState(date = "2026-12-18", morningSilenced = true, mutedSlot = Slot.EVENING)
        StateStore(app).save(state)
        assertEquals(state, StateStore(app).load())
    }

    @Test fun clearResetsStateCancelsSnoozeAndRestartsReminderInWindow() {
        state.save(seedCheckIn().copy(snoozeUntil = System.currentTimeMillis() + 300_000))
        send(GuardService.ACTION_REFRESH)
        assertNull(GuardService.reminder.value)
        assertEquals(5, alarms.size)
        val before = System.currentTimeMillis()
        records.clearAndReset(cfg)
        send(GuardService.ACTION_REFRESH)
        assertTrue(records.all().isEmpty())
        assertEquals(DayState(date), state.load())
        assertEquals(Reminder(date, Slot.MORNING), GuardService.reminder.value?.reminder)
        assertEquals(4, alarms.size)
        assertTrue(records.wasCleared(before))
        assertFalse(records.wasCleared(System.currentTimeMillis() + 1))
    }

    @Test fun oldClearWithMissingRecordKeyIsRepaired() {
        state.save(DayState(date, morningDone = true, eveningDone = true, mutedSlot = Slot.MORNING))
        send(GuardService.ACTION_START)
        assertEquals(DayState(date), state.load())
        assertEquals(Slot.MORNING, GuardService.reminder.value?.reminder?.slot)
    }

    @Test fun testDespiteCheckInShowsBothActionsAndLeavesRealDataUntouched() {
        val saved = seedCheckIn()
        send(GuardService.ACTION_TEST)
        assertTrue(requireNotNull(GuardService.reminder.value).reminder.isTest)
        val n = requireNotNull(notification)
        assertEquals("测试提醒", n.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(listOf("我马上去打", "5分钟后通知我"), n.actions.map { it.title.toString() })
        send(GuardService.ACTION_REFRESH)
        assertTrue(requireNotNull(GuardService.reminder.value).reminder.isTest)
        answer(ReminderChoice.GO)
        assertNull(GuardService.reminder.value)
        assertNull(notification)
        assertEquals(saved, state.load())
        assertEquals(1, records.all().size)
    }

    @Test fun snoozingTestDoesNotReplaceProductionAlarm() {
        val now = System.currentTimeMillis()
        val saved = seedCheckIn().copy(snoozeUntil = now + 90_000)
        state.save(saved)
        send(GuardService.ACTION_START)
        send(GuardService.ACTION_TEST)
        answer(ReminderChoice.SNOOZE)
        assertNull(GuardService.reminder.value)
        assertEquals(saved, state.load())
        assertEquals(6, alarms.size)
        assertTrue(alarms.any { it.triggerAtMs == saved.snoozeUntil })
        assertTrue(alarms.any { it.triggerAtMs in (now + Reminder.SNOOZE_MS)..(System.currentTimeMillis() + Reminder.SNOOZE_MS) })
        AlarmScheduler.cancelTest(app)
        assertEquals(5, alarms.size)
    }

    @Test fun pausedGuardAllowsTestAndTimeoutWithoutWritingState() {
        ConfigStore(app).save(cfg.copy(watchEnabled = false))
        val saved = seedCheckIn()
        send(GuardService.ACTION_TEST)
        assertTrue(requireNotNull(GuardService.reminder.value).reminder.isTest)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertNull(GuardService.reminder.value)
        assertEquals(saved, state.load())
        assertTrue(alarms.isEmpty())
    }

    @Test fun liveReminderPreemptsTestAndRejectsStaleTestAction() {
        seedCheckIn()
        send(GuardService.ACTION_TEST)
        val test = requireNotNull(GuardService.reminder.value).reminder
        records.clearAndReset(cfg)
        send(GuardService.ACTION_REFRESH)
        service.onStartCommand(GuardService.responseIntent(app, test, ReminderChoice.GO), 0, 3)
        assertEquals(Reminder(date, Slot.MORNING), GuardService.reminder.value?.reminder)
        assertFalse(state.load().morningSilenced)
    }

    @Test fun popupVolumeKeysMuteTestWithoutMutingRealReminder() {
        val saved = seedCheckIn()
        send(GuardService.ACTION_TEST)
        val popup = Robolectric.buildActivity(ReminderActivity::class.java).setup()
        try {
            val activity = popup.get()
            repeat(3) {
                val key = KeyEvent.KEYCODE_VOLUME_DOWN
                assertTrue(activity.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)))
                service.onStartCommand(requireNotNull(shadowOf(app).nextStartedService), 0, 4)
            }
            assertTrue(requireNotNull(GuardService.reminder.value).muted)
            assertEquals(saved, state.load())
            answer(ReminderChoice.GO)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertTrue(activity.isFinishing)
        } finally {
            popup.pause().stop().destroy()
        }
    }

    @Test fun goNotificationLaunchesCloudAppAndArmsFiveMinuteAlarm() {
        val cloud = ComponentName("com.kdweibo.client", "com.kdweibo.client.Home")
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(cloud).exported = true
            addIntentFilterForActivity(cloud, IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            })
        }
        send(GuardService.ACTION_START)
        val go = shadowOf(requireNotNull(notification).actions.first().actionIntent)
        assertTrue(go.isActivity)
        val activity = Robolectric.buildActivity(ReminderActivity::class.java, go.savedIntent).create()
        try {
            assertEquals(cloud, shadowOf(app).nextStartedActivity.component)
            val before = System.currentTimeMillis()
            service.onStartCommand(requireNotNull(shadowOf(app).nextStartedService), 0, 6)
            val saved = state.load()
            assertEquals(Slot.MORNING, saved.followUpSlot)
            assertFalse(saved.morningDone)
            assertNull(GuardService.reminder.value)
            assertNull(notification)
            assertTrue(saved.snoozeUntil in (before + 300_000)..(System.currentTimeMillis() + 300_000))
            assertTrue(alarms.any { it.triggerAtMs == saved.snoozeUntil })
        } finally {
            activity.destroy()
        }
    }

    @Test fun followUpSurvivesRefreshAndCancelsAfterCheckIn() {
        seedCheckIn()
        state.save(DayState(date, followUpSlot = Slot.MORNING, snoozeUntil = System.currentTimeMillis() - 1))
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL
        send(GuardService.ACTION_START)
        val first = state.load()
        assertEquals(AlertMode.VIBRATE, GuardService.reminder.value?.mode)
        assertTrue(alarms.any { it.triggerAtMs == first.snoozeUntil })
        send(GuardService.ACTION_REFRESH)
        assertEquals(AlertMode.VIBRATE, GuardService.reminder.value?.mode)
        assertEquals(first.snoozeUntil, state.load().snoozeUntil)
        val audio = app.getSystemService(AudioManager::class.java)
        for ((ringer, expected) in listOf(AudioManager.RINGER_MODE_SILENT to AlertMode.QUIET,
            AudioManager.RINGER_MODE_NORMAL to AlertMode.VIBRATE)) {
            audio.ringerMode = ringer
            app.sendBroadcast(Intent(AudioManager.RINGER_MODE_CHANGED_ACTION))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(expected, GuardService.reminder.value?.mode)
        }
        state.save(first.copy(followUpUntil = System.currentTimeMillis() - 1))
        send(GuardService.ACTION_REFRESH)
        assertNull(GuardService.reminder.value)
        assertNull(notification)
        assertTrue(alarms.any { it.triggerAtMs == first.snoozeUntil })
        state.save(state.load().checkedIn(Slot.MORNING, "08:18"))
        send(GuardService.ACTION_REFRESH)
        assertFalse(alarms.any { it.triggerAtMs == first.snoozeUntil })
        assertNull(GuardService.reminder.value)
    }

    @Test fun missingCloudAppStillArmsTheFollowUp() {
        send(GuardService.ACTION_START)
        val go = shadowOf(requireNotNull(notification).actions.first().actionIntent).savedIntent
        val activity = Robolectric.buildActivity(ReminderActivity::class.java, go).create()
        try {
            assertNull(shadowOf(app).nextStartedActivity)
            service.onStartCommand(requireNotNull(shadowOf(app).nextStartedService), 0, 7)
            assertNull(GuardService.reminder.value)
            assertEquals(Slot.MORNING, state.load().followUpSlot)
            assertTrue(alarms.any { it.triggerAtMs == state.load().snoozeUntil })
        } finally {
            activity.destroy()
        }
    }

    @Test fun testAlarmActuallyTriggersWhileGuardPaused() {
        ConfigStore(app).save(cfg.copy(watchEnabled = false))
        val saved = seedCheckIn()
        send(GuardService.ACTION_TEST)
        answer(ReminderChoice.SNOOZE)
        assertNull(GuardService.reminder.value)
        val next = alarms.single()
        shadowOf(app.getSystemService(AlarmManager::class.java)).fireAlarm(next)
        shadowOf(Looper.getMainLooper()).idle()
        val intent = requireNotNull(shadowOf(app).nextStartedService)
        assertEquals(GuardService.ACTION_TEST, intent.action)
        service.onStartCommand(intent, 0, 5)
        assertTrue(requireNotNull(GuardService.reminder.value).reminder.isTest)
        assertEquals(saved, state.load())
    }

    @Test fun clearedNotificationIsIgnoredButNewCheckInStillWorks() {
        ConfigStore(app).save(cfg.copy(cancelOriginal = false, confirmNotification = false))
        val oldTime = System.currentTimeMillis() - 1000
        val listener = Robolectric.buildService(CheckInNotificationListener::class.java).create()
        try {
            val payload = Notification.Builder(app, "attendance")
                .setContentTitle("云之家").setContentText("上班打卡成功，打卡时间：08:02:00").build()
            fun publish(time: Long) {
                val pkg = "com.kdweibo.client"
                @Suppress("DEPRECATION")
                listener.get().onNotificationPosted(StatusBarNotification(
                    pkg, pkg, 42, null, 12345, 0, 0, payload, Process.myUserHandle(), time
                ))
            }
            records.clearAndReset(cfg)
            publish(oldTime)
            assertTrue(records.all().isEmpty())
            assertFalse(state.load().morningDone)
            publish(System.currentTimeMillis() + 1)
            assertEquals(1, records.all().size)
            assertTrue(state.load().morningDone)
        } finally {
            listener.destroy()
        }
    }
}
