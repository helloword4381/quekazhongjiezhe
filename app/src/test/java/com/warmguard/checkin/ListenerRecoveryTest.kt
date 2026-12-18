package com.warmguard.checkin

import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.service.notification.NotificationListenerService
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.service.CheckInNotificationListener
import com.warmguard.checkin.service.GuardService
import com.warmguard.checkin.service.ListenerRecovery
import com.warmguard.checkin.util.Notifier
import com.warmguard.checkin.util.OemCompat
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService
import java.time.Duration

@Implements(NotificationListenerService::class)
class BindingShadow : ShadowService() {
    companion object {
        val calls = mutableListOf<String>()
        var rejectUnbind = false

        @JvmStatic @Implementation
        fun requestRebind(component: ComponentName) {
            assertEquals(CheckInNotificationListener::class.java.name, component.className)
            calls.add("bind")
        }

        @JvmStatic @Implementation(minSdk = 34)
        fun requestUnbind(component: ComponentName) {
            assertEquals(CheckInNotificationListener::class.java.name, component.className)
            calls.add("unbind")
            if (rejectUnbind) throw SecurityException("unavailable")
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [BindingShadow::class])
class ListenerRecoveryTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val calls get() = BindingShadow.calls
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))
    private val config get() = ConfigStore(app)

    private fun access(granted: Boolean) {
        notifications.setNotificationListenerAccessGranted(
            ComponentName(app, CheckInNotificationListener::class.java), granted
        )
    }

    private fun advance(seconds: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
    }

    @Before fun setup() {
        calls.clear()
        BindingShadow.rejectUnbind = false
        access(true)
        Notifier.ensureChannels(app)
        config.save(config.load().copy(watchEnabled = true, morningPanicUntil = 0, eveningPanicUntil = 0))
    }

    @After fun teardown() {
        ListenerRecovery.cancel()
    }

    @Test fun restartCoalescesRequestsAndStopsAfterTimeoutUntilRetried() {
        val guard = Robolectric.buildService(GuardService::class.java).create()
        try {
            guard.get().onStartCommand(Intent(GuardService.ACTION_START), 0, 1)
            advance(1)
            assertEquals(listOf("bind"), calls)
            ListenerRecovery.ensure(app, retryFailed = true)
            guard.get().onStartCommand(Intent(GuardService.ACTION_REFRESH), 0, 2)
            advance(3)
            assertEquals(listOf("bind", "unbind", "bind"), calls)
            assertFalse(CheckInNotificationListener.connected)
            assertTrue(OemCompat.hasNotificationAccess(app))
            assertNull(notifications.getNotification(Notifier.ID_WARN))
            advance(60)
            assertEquals(listOf("bind", "unbind", "bind", "bind"), calls)
            assertTrue(ListenerRecovery.failed)
            assertNotNull(notifications.getNotification(Notifier.ID_WARN))
            guard.get().onStartCommand(Intent(GuardService.ACTION_REFRESH), 0, 3)
            advance(20)
            assertEquals(4, calls.size)
            ListenerRecovery.ensure(app, retryFailed = true)
            advance(1)
            assertFalse(ListenerRecovery.failed)
            assertNull(notifications.getNotification(Notifier.ID_WARN))
            assertEquals(5, calls.size)
        } finally {
            guard.destroy()
        }
    }

    @Test fun connectionCancelsRecoveryAndOldCallbackCannotDisconnectReplacement() {
        val first = Robolectric.buildService(CheckInNotificationListener::class.java).create()
        val second = Robolectric.buildService(CheckInNotificationListener::class.java).create()
        try {
            ListenerRecovery.ensure(app)
            advance(1)
            first.get().onListenerConnected()
            advance(20)
            assertEquals(listOf("bind"), calls)
            first.get().onListenerDisconnected()
            assertFalse(CheckInNotificationListener.connected)
            assertNull(notifications.getNotification(Notifier.ID_WARN))
            advance(1)
            assertEquals(listOf("bind", "bind"), calls)
            second.get().onListenerConnected()
            first.get().onListenerDisconnected()
            ListenerRecovery.ensure(app, retryFailed = true)
            advance(30)
            assertTrue(CheckInNotificationListener.connected)
            assertEquals(2, calls.size)
        } finally {
            first.destroy()
            second.destroy()
        }
    }

    @Test fun accessRevocationOrPausingGuardCancelsOutstandingRetries() {
        ListenerRecovery.ensure(app)
        advance(1)
        access(false)
        advance(20)
        ListenerRecovery.ensure(app, retryFailed = true)
        advance(20)
        assertEquals(listOf("bind"), calls)
        access(true)
        ListenerRecovery.ensure(app)
        config.save(config.load().copy(watchEnabled = false))
        advance(20)
        assertEquals(listOf("bind"), calls)
        assertFalse(ListenerRecovery.failed)
    }

    @Test fun deniedResetStillRequestsRebind() {
        BindingShadow.rejectUnbind = true
        ListenerRecovery.ensure(app)
        advance(4)
        assertEquals(listOf("bind", "unbind", "bind"), calls)
    }
}
