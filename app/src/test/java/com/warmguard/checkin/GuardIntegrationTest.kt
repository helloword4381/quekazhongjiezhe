package com.warmguard.checkin

import android.app.AlarmManager
import android.app.Application
import android.app.KeyguardManager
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
import android.view.View.MeasureSpec
import android.view.WindowManager
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import com.warmguard.checkin.data.CheckInRecord
import com.warmguard.checkin.data.Config as GuardConfig
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.DebugNotice
import com.warmguard.checkin.data.NoticeDebugStore
import com.warmguard.checkin.data.RecordStore
import com.warmguard.checkin.data.StateStore
import com.warmguard.checkin.data.Slot
import com.warmguard.checkin.data.SoundMode
import com.warmguard.checkin.service.AlarmScheduler
import com.warmguard.checkin.service.AlertMode
import com.warmguard.checkin.service.CheckInNotificationListener
import com.warmguard.checkin.service.FollowUpFrame
import com.warmguard.checkin.service.GuardService
import com.warmguard.checkin.service.PanicController
import com.warmguard.checkin.service.Reminder
import com.warmguard.checkin.service.ReminderChoice
import com.warmguard.checkin.util.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNotificationManager
import org.robolectric.shadows.ShadowSettings
import java.time.Duration
import java.time.LocalDate

@Implements(NotificationManager::class)
class FullScreenAllowed : ShadowNotificationManager() {
    @Implementation(minSdk = 34)
    fun canUseFullScreenIntent() = true
}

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

    @Test fun popupHandsVolumeUpToAlarmOnlyOnNewPressAtFullGain() {
        val audio = app.getSystemService(AudioManager::class.java)
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 1, 0)
        ConfigStore(app).save(cfg.copy(soundMode = SoundMode.BEEP))
        send(GuardService.ACTION_START)
        val popup = Robolectric.buildActivity(ReminderActivity::class.java).setup()
        try {
            val activity = popup.get()
            val up = KeyEvent.KEYCODE_VOLUME_UP
            val down = KeyEvent.KEYCODE_VOLUME_DOWN
            fun localKey(key: Int, repeats: Int = 0) {
                assertTrue(activity.onKeyDown(key, KeyEvent(100, 100, KeyEvent.ACTION_DOWN, key, repeats)))
                service.onStartCommand(requireNotNull(shadowOf(app).nextStartedService), 0, 4)
            }
            assertEquals(AudioManager.STREAM_ALARM, activity.volumeControlStream)
            localKey(down)
            assertEquals(90, GuardService.reminder.value?.volume)
            localKey(up)
            localKey(up, 1)
            assertEquals(100, GuardService.reminder.value?.volume)
            assertTrue(activity.onKeyUp(up, KeyEvent(KeyEvent.ACTION_UP, up)))
            assertEquals(1, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            // 交回窗口处理，应用不再吞掉音量加，也不直接写系统音量。
            assertFalse(activity.onKeyDown(up, KeyEvent(KeyEvent.ACTION_DOWN, up)))
            assertFalse(activity.onKeyUp(up, KeyEvent(KeyEvent.ACTION_UP, up)))
            repeat(3) { localKey(down) }
            assertEquals(Slot.MORNING, state.load().mutedSlot)
            localKey(up)
            send(GuardService.ACTION_REFRESH)
            assertFalse(requireNotNull(GuardService.reminder.value).muted)
            assertNull(state.load().mutedSlot)
            assertEquals(100, ConfigStore(app).load().volumePercent)
        } finally {
            popup.pause().stop().destroy()
        }
    }

    @Test fun playbackResetsTemporaryVolumeAtRoundEndAndStopsOnMute() {
        val settings = cfg.copy(ringDurationSec = 3, ringRestSec = 1, volumePercent = 85, soundMode = SoundMode.BEEP)
        ConfigStore(app).save(settings)
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        var session = Reminder.test().session(settings, DayState(), AlertMode.RING)
        var rounds = 0
        lateinit var player: PanicController
        player = PanicController(app) {
            rounds++
            session = session.nextRound(it)
            player.update(scope, session)
        }
        try {
            player.update(scope, session)
            session = session.volumeKey(true, 10, false)
            player.update(scope, session)
            assertEquals(75, session.volume)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3100))
            assertEquals(85, session.volume)
            assertEquals(1, rounds)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1100))
            player.update(scope, session.copy(muted = true))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
            assertEquals(1, rounds)
        } finally {
            player.stop()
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

    private fun nextFollowUp() {
        state.save(state.load().copy(snoozeUntil = System.currentTimeMillis() - 1))
        send(GuardService.ACTION_ALARM_CHECK)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
    }

    @Test @Config(sdk = [34, 35])
    fun firstAlarmAndRegularSnoozeShowOverlayWithoutGoingToCloud() {
        ShadowSettings.setCanDrawOverlays(true)
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL
        send(GuardService.ACTION_ALARM_CHECK)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(AlertMode.RING, GuardService.reminder.value?.mode)
        assertTrue(notification?.fullScreenIntent != null)
        val first = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(first.isShowing)
        assertEquals("上班打卡提醒", first.findViewById<TextView>(R.id.follow_title).text.toString())
        send(GuardService.ACTION_REFRESH)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(first, ShadowDialog.getLatestDialog())
        first.findViewById<Button>(R.id.follow_snooze).performClick()
        service.onStartCommand(requireNotNull(shadowOf(app).nextStartedService), 0, 2)
        assertFalse(first.isShowing)
        assertNull(state.load().followUpSlot)
        assertTrue(state.load().snoozeUntil > System.currentTimeMillis())

        nextFollowUp()
        val second = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(second !== first && second.isShowing)
        assertEquals(AlertMode.RING, GuardService.reminder.value?.mode)
        records.add(CheckInRecord(1, date, Slot.MORNING, "08:18", "08:18:00", "", 1, "manual", "", ""))
        state.save(state.load().checkedIn(Slot.MORNING, "08:18"))
        send(GuardService.ACTION_REFRESH)
        assertFalse(second.isShowing)
    }

    @Test @Config(sdk = [34, 35], shadows = [FullScreenAllowed::class])
    fun firstAlarmOnLockScreenRequestsPageOnceAndFallsBackOnUnlock() {
        ShadowSettings.setCanDrawOverlays(true)
        val lock = shadowOf(app.getSystemService(KeyguardManager::class.java))
        lock.setKeyguardLocked(true)
        send(GuardService.ACTION_ALARM_CHECK)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(ReminderActivity::class.java.name, shadowOf(app).nextStartedActivity?.component?.className)
        assertNull(ShadowDialog.getLatestDialog())
        send(GuardService.ACTION_REFRESH)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertNull(shadowOf(app).nextStartedActivity)
        lock.setKeyguardLocked(false)
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ShadowDialog.getLatestDialog()?.isShowing == true)
    }

    @Test @Config(sdk = [34, 35])
    fun firstAlarmRespectsOverlayPermissionAndDoesNotCoverVisiblePage() {
        ShadowSettings.setCanDrawOverlays(false)
        send(GuardService.ACTION_ALARM_CHECK)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertNull(ShadowDialog.getLatestDialog())
        assertTrue(notification?.fullScreenIntent != null)
        val screen = Robolectric.buildActivity(ReminderActivity::class.java).setup()
        try {
            ShadowSettings.setCanDrawOverlays(true)
            send(GuardService.ACTION_REFRESH)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertNull(ShadowDialog.getLatestDialog())
        } finally {
            screen.pause().stop().destroy()
        }
    }

    @Test @Config(sdk = [34, 35], shadows = [FullScreenAllowed::class])
    fun disabledReminderChannelPreventsManualLockScreenLaunch() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        assertTrue(Notifier.hasHighPriorityReminder(app))
        app.getSystemService(NotificationManager::class.java).deleteNotificationChannel(Notifier.CH_PANIC)
        assertFalse(Notifier.hasHighPriorityReminder(app))
        send(GuardService.ACTION_ALARM_CHECK)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertNull(shadowOf(app).nextStartedActivity)
        assertNull(ShadowDialog.getLatestDialog())
        answer(ReminderChoice.SNOOZE)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test @Config(sdk = [34, 35])
    fun eveningAlarmReplacesBackgroundTestAndClosesWhenReminderPageOpens() {
        ShadowSettings.setCanDrawOverlays(true)
        ConfigStore(app).save(cfg.copy(watchEnabled = false))
        send(GuardService.ACTION_TEST)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val test = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(test.isShowing)
        ConfigStore(app).save(cfg.copy(morningPanicUntil = 0, eveningPanic = 0, eveningPanicUntil = 1440))
        send(GuardService.ACTION_ALARM_CHECK)
        assertFalse(test.isShowing)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val evening = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(evening.isShowing)
        assertEquals("下班打卡提醒", evening.findViewById<TextView>(R.id.follow_title).text.toString())
        val screen = Robolectric.buildActivity(ReminderActivity::class.java).setup()
        try {
            assertFalse(evening.isShowing)
            assertEquals(Slot.EVENING, GuardService.reminder.value?.reminder?.slot)
        } finally {
            screen.pause().stop().destroy()
        }
    }

    @Test @Config(sdk = [34, 35])
    fun backgroundTestOverlayTimesOutWithoutChangingAttendance() {
        ShadowSettings.setCanDrawOverlays(true)
        val original = seedCheckIn()
        send(GuardService.ACTION_TEST)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(dialog.isShowing)
        assertEquals("测试提醒", dialog.findViewById<TextView>(R.id.follow_title).text.toString())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Reminder.TEST_MS))
        assertFalse(dialog.isShowing)
        assertEquals(original, state.load())
    }

    @Test fun followUpKeepsFullLabelsAndSizesCardFromAvailableWidth() {
        ShadowSettings.setCanDrawOverlays(true)
        send(GuardService.ACTION_START)
        answer(ReminderChoice.GO)
        nextFollowUp()
        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, dialog.window!!.attributes.width)
        assertEquals("未检测到上班打卡", dialog.findViewById<TextView>(R.id.follow_title).text.toString())
        assertEquals("去云之家打卡", dialog.findViewById<Button>(R.id.follow_go).text.toString())
        assertEquals("5 分钟后提醒我", dialog.findViewById<Button>(R.id.follow_snooze).text.toString())
        val card = dialog.findViewById<ScrollView>(R.id.follow_card)
        val host = card.parent as FollowUpFrame
        val density = host.resources.displayMetrics.density
        for (width in listOf(320, 390, 800, 360)) {
            host.measure(
                MeasureSpec.makeMeasureSpec((width * density).toInt(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((640 * density).toInt(), MeasureSpec.AT_MOST)
            )
            host.layout(0, 0, host.measuredWidth, host.measuredHeight)
            assertEquals(minOf(width - 32, 384) * density, card.width.toFloat(), 1f)
            assertEquals(card.left.toFloat(), (host.width - card.right).toFloat(), 1f)
            for (id in listOf(R.id.follow_title, R.id.follow_note, R.id.follow_go, R.id.follow_snooze)) {
                val view = dialog.findViewById<TextView>(id)
                val layout = requireNotNull(view.layout)
                assertEquals(view.text.length, layout.getLineEnd(layout.lineCount - 1))
                assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
            }
        }
    }

    @Test fun everyMissedFollowUpPresentsOneSilentPopupUntilCheckIn() {
        ShadowSettings.setCanDrawOverlays(true)
        send(GuardService.ACTION_START)
        answer(ReminderChoice.GO)
        assertNull(ShadowDialog.getLatestDialog())
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL
        nextFollowUp()
        val first = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(first.isShowing)
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, first.window!!.attributes.type)
        assertEquals(AlertMode.VIBRATE, GuardService.reminder.value?.mode)
        assertTrue(notification?.fullScreenIntent != null)
        send(GuardService.ACTION_REFRESH)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(first, ShadowDialog.getLatestDialog())
        assertTrue(first.findViewById<Button>(R.id.follow_snooze).performClick())
        service.onStartCommand(requireNotNull(shadowOf(app).nextStartedService), 0, 8)
        assertFalse(first.isShowing)
        assertNull(GuardService.reminder.value)
        assertTrue(state.load().snoozeUntil > System.currentTimeMillis())
        assertEquals(Slot.MORNING, state.load().followUpSlot)

        nextFollowUp()
        val second = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(second !== first && second.isShowing)
        assertEquals(AlertMode.VIBRATE, GuardService.reminder.value?.mode)
        records.add(CheckInRecord(1, date, Slot.MORNING, "08:18", "08:18:00", "", 1, "manual", "", ""))
        state.save(state.load().checkedIn(Slot.MORNING, "08:18"))
        send(GuardService.ACTION_REFRESH)
        assertFalse(second.isShowing)
        assertNull(notification)
        assertNull(state.load().followUpSlot)
    }

    @Test fun unansweredPopupClosesAndAppearsAgainNextRound() {
        ShadowSettings.setCanDrawOverlays(true)
        send(GuardService.ACTION_START)
        answer(ReminderChoice.GO)
        nextFollowUp()
        val first = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(first.isShowing)
        val due = state.load().snoozeUntil
        state.save(state.load().copy(followUpUntil = System.currentTimeMillis() - 1))
        send(GuardService.ACTION_REFRESH)
        assertFalse(first.isShowing)
        assertNull(notification)
        assertTrue(alarms.any { it.triggerAtMs == due })
        nextFollowUp()
        val next = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(next !== first && next.isShowing)
        val screen = Robolectric.buildActivity(ReminderActivity::class.java).setup()
        try {
            assertFalse(next.isShowing)
        } finally {
            screen.pause().stop().destroy()
        }
    }

    @Test fun quietFollowUpPopupCanOpenCloudAgainWithoutRinging() {
        ShadowSettings.setCanDrawOverlays(true)
        val cloud = ComponentName("com.kdweibo.client", "com.kdweibo.client.Home")
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(cloud).exported = true
            addIntentFilterForActivity(cloud, IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            })
        }
        send(GuardService.ACTION_START)
        answer(ReminderChoice.GO)
        nextFollowUp()
        assertEquals(AlertMode.QUIET, GuardService.reminder.value?.mode)
        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        dialog.findViewById<Button>(R.id.follow_go).performClick()
        val go = requireNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(ReminderActivity::class.java.name, go.component?.className)
        val action = Robolectric.buildActivity(ReminderActivity::class.java, go).create()
        try {
            assertEquals(cloud, shadowOf(app).nextStartedActivity.component)
            service.onStartCommand(requireNotNull(shadowOf(app).nextStartedService), 0, 9)
            assertFalse(dialog.isShowing)
            assertNull(GuardService.reminder.value)
            assertEquals(Slot.MORNING, state.load().followUpSlot)
            assertFalse(state.load().morningDone)
        } finally {
            action.destroy()
        }
    }

    @Test @Config(shadows = [FullScreenAllowed::class])
    fun lockedFollowUpRequestsReminderActivityWhenFullScreenNotificationWasMissed() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        send(GuardService.ACTION_START)
        answer(ReminderChoice.GO)
        nextFollowUp()
        assertNull(ShadowDialog.getLatestDialog())
        val launch = requireNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(ReminderActivity::class.java.name, launch.component?.className)
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        send(GuardService.ACTION_REFRESH)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertNull(shadowOf(app).nextStartedActivity)
        // 厂商没有实际拉起锁屏页面，本轮内解锁后仍应能看到悬浮窗。
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ShadowDialog.getLatestDialog()?.isShowing == true)
    }

    @Test fun unlockingAfterFollowUpEndedDoesNotShowStalePopup() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        send(GuardService.ACTION_START)
        answer(ReminderChoice.GO)
        nextFollowUp()
        answer(ReminderChoice.SNOOZE)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(ShadowDialog.getLatestDialog())
        assertNull(GuardService.reminder.value)
    }

    @Test fun noOverlayWithoutPermissionOrWhenFullScreenIsAlreadyVisible() {
        ShadowSettings.setCanDrawOverlays(false)
        send(GuardService.ACTION_START)
        answer(ReminderChoice.GO)
        nextFollowUp()
        assertNull(ShadowDialog.getLatestDialog())
        assertTrue(notification?.fullScreenIntent != null)
        val screen = Robolectric.buildActivity(ReminderActivity::class.java).setup()
        try {
            ShadowSettings.setCanDrawOverlays(true)
            send(GuardService.ACTION_REFRESH)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertNull(ShadowDialog.getLatestDialog())
            assertNull(shadowOf(app).nextStartedActivity)
        } finally {
            screen.pause().stop().destroy()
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

    @Test fun excludedNotificationsAreNeverOpenedOnDeliveryOrBackfill() {
        val cloud = "com.kdweibo.client"
        ConfigStore(app).save(cfg.copy(watchPackages = setOf(cloud), cancelOriginal = false))
        val listener = Robolectric.buildService(CheckInNotificationListener::class.java).create()
        try {
            val payload = Notification.Builder(app, "attendance")
                .setContentTitle("云之家").setContentText("打卡成功，打卡时间：08:02:00").build()
            var reads = 0
            @Suppress("DEPRECATION")
            fun notice(pkg: String) = object : StatusBarNotification(
                pkg, pkg, 42, null, 12345, 0, 0, payload, Process.myUserHandle(), System.currentTimeMillis()
            ) {
                override fun getNotification(): Notification {
                    reads++
                    return super.getNotification()
                }
            }
            val service = listener.get()
            val excluded = notice("com.tencent.mm")
            val allowed = notice(cloud)
            // Android 构造通知时会读取分组信息，只统计交给监听服务后的访问。
            reads = 0
            shadowOf(service).addActiveNotification(excluded)
            service.onNotificationPosted(excluded)
            service.onListenerConnected()
            assertEquals(0, reads)
            assertTrue(NoticeDebugStore.load(app).isEmpty())
            assertTrue(records.all().isEmpty())
            assertFalse(state.load().morningDone)

            shadowOf(service).addActiveNotification(allowed)
            service.onListenerConnected()
            assertEquals(1, reads)
            assertEquals(cloud, records.all().single().packageName)
            assertTrue(NoticeDebugStore.load(app).isEmpty())
            service.onNotificationPosted(allowed)
            assertEquals(cloud, NoticeDebugStore.load(app).single().pkg)

            ConfigStore(app).save(cfg.copy(watchPackages = emptySet()))
            service.onNotificationPosted(allowed)
            assertEquals(2, reads)
            assertTrue(NoticeDebugStore.load(app).isEmpty())
            assertTrue(records.all().single().rawText.isEmpty())
            assertTrue(state.load().morningDone)
        } finally {
            listener.destroy()
        }
    }

    @Test fun upgradeAndListEditsPurgeOtherAppsEvenIfAddedAgain() {
        val cloud = "com.kdweibo.client"
        val wechat = "com.tencent.mm"
        val keep = DebugNotice(cloud, "云之家", "普通通知", 1)
        val drop = DebugNotice(wechat, "微信", "旧消息", 2)
        val cache = app.getSharedPreferences("guard_debug", 0)
        cache.edit().putString("debug_notices", NoticeDebugStore.encode(listOf(drop, keep))).apply()
        app.getSharedPreferences("guard_config", 0).edit().clear().putString("watchPackages", cloud).apply()
        val store = ConfigStore(app)
        assertEquals(setOf(cloud), store.load().watchPackages)
        assertFalse(cache.getString("debug_notices", null)!!.contains("旧消息"))
        NoticeDebugStore.add(app, drop)
        store.save(cfg)
        assertEquals(listOf(keep), NoticeDebugStore.load(app))
        NoticeDebugStore.add(app, drop)
        assertEquals(listOf(drop, keep), NoticeDebugStore.load(app))
        store.save(cfg.copy(watchPackages = setOf(cloud)))
        store.save(cfg)
        assertEquals(listOf(keep), NoticeDebugStore.load(app))
        store.save(cfg.copy(watchPackages = emptySet()))
        assertFalse(cache.contains("debug_notices"))
        assertTrue(store.load().watchPackages.isEmpty())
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
