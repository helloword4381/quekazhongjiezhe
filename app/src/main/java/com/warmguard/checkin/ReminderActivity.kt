package com.warmguard.checkin

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.core.content.ContextCompat
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.StateStore
import com.warmguard.checkin.service.AlertMode
import com.warmguard.checkin.service.AlertSession
import com.warmguard.checkin.service.GuardService
import com.warmguard.checkin.service.Reminder
import com.warmguard.checkin.service.ReminderChoice
import com.warmguard.checkin.ui.GuardTheme
import com.warmguard.checkin.ui.WarmBrown
import com.warmguard.checkin.ui.WarmCard
import com.warmguard.checkin.ui.WarmCream
import com.warmguard.checkin.ui.WarmOrangeSoft
import com.warmguard.checkin.ui.WhiteCard
import com.warmguard.checkin.util.OemCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private data class AlarmLevel(val current: Int, val maximum: Int)

/** 锁屏弹窗不展示打卡记录。 */
class ReminderActivity : ComponentActivity() {
    private var alarmLevel by mutableStateOf<AlarmLevel?>(null)
    private var systemVolumeUp = false
    private val readAlarmLevel = Runnable {
        val audio = getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_ALARM
        alarmLevel = AlarmLevel(audio.getStreamVolume(stream), audio.getStreamMaxVolume(stream))
    }

    companion object {
        private val showing = MutableStateFlow(false)
        internal val visible = showing.asStateFlow()
        private const val ACTION_GO = "com.warmguard.checkin.GO_CHECK_IN"
        fun goIntent(ctx: Context, reminder: Reminder) =
            Intent(ctx, ReminderActivity::class.java).setAction(ACTION_GO)
                .putExtra("date", reminder.date).putExtra("slot", reminder.slot.name)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleGo(intent)
    }

    // 通知按钮直接使用 Activity PendingIntent，避免后台服务尝试拉起其他应用。
    private fun handleGo(intent: Intent): Boolean {
        if (intent.action != ACTION_GO) return false
        val current = GuardService.reminder.value?.reminder
        val active = current?.takeIf { it.isTest } ?:
            Reminder.current(ConfigStore.get(this).load(), StateStore(this).load())
        if (active != null && active.date == intent.getStringExtra("date") &&
            active.slot.name == intent.getStringExtra("slot")
        ) {
            choose(active, ReminderChoice.GO)
            return true
        }
        return false
    }

    private fun choose(reminder: Reminder, choice: ReminderChoice) {
        ContextCompat.startForegroundService(this, GuardService.responseIntent(this, reminder, choice))
        if (choice != ReminderChoice.GO) return
        val opened = listOf("com.kdweibo.client", "com.kingdee.eas.ttalk").any { pkg ->
            try {
                val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return@any false
                startActivity(launch)
                true
            } catch (_: android.content.ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
        if (!opened) {
            Toast.makeText(this, "无法打开云之家，请检查是否已安装或手动打开", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (handleGo(intent)) return
        volumeControlStream = AudioManager.STREAM_ALARM
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        // 进程被回收后点击旧通知时，先重新核对本地状态并恢复服务。
        if (GuardService.reminder.value == null) {
            if (Reminder.current(ConfigStore.get(this).load(), StateStore(this).load()) == null) {
                finish()
                return
            }
            GuardService.start(this)
            lifecycleScope.launch {
                val restored = withTimeoutOrNull(3000L) { GuardService.reminder.filterNotNull().first() }
                if (restored == null) finish() else showReminder()
            }
        } else {
            showReminder()
        }
    }

    private fun showReminder() {
        setContent {
            val session by GuardService.reminder.collectAsState()
            val alert = session
            if (alert == null) {
                LaunchedEffect(Unit) { finish() }
            } else {
                GuardTheme {
                    ReminderPopup(alert, alarmLevel) { choice ->
                        choose(alert.reminder, choice)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!isFinishing) showing.value = true
    }

    override fun onStop() {
        showing.value = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        readAlarmLevel.run()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) readAlarmLevel.run()
    }

    override fun onPause() {
        window.decorView.removeCallbacks(readAlarmLevel)
        systemVolumeUp = false
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val down = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        val alert = GuardService.reminder.value
        if ((down || keyCode == KeyEvent.KEYCODE_VOLUME_UP) && alert != null) {
            // 必须在满音量时重新按下，避免长按调节本轮音量时顺带改变系统闹钟。
            if (!down) {
                if (event.repeatCount == 0) systemVolumeUp = alert.canRaiseAlarm
                if (systemVolumeUp && alert.canRaiseAlarm) {
                    return super.onKeyDown(keyCode, event)
                }
            }
            GuardService.volumeKey(this, down, event.eventTime, event.repeatCount > 0)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP && systemVolumeUp) {
            systemVolumeUp = false
            window.decorView.removeCallbacks(readAlarmLevel)
            window.decorView.postDelayed(readAlarmLevel, 250)
            return super.onKeyUp(keyCode, event)
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) return true
        return super.onKeyUp(keyCode, event)
    }
}

@Composable
private fun ReminderPopup(alert: AlertSession, alarmLevel: AlarmLevel?, choose: (ReminderChoice) -> Unit) {
    val slot = alert.reminder.slot.label
    val accent = Color(0xFFB83F18)
    Box(
        Modifier.fillMaxSize().background(WarmCream).verticalScroll(rememberScrollState()).padding(22.dp),
        contentAlignment = Alignment.Center,
    ) {
        WhiteCard(Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(Icons.Rounded.Alarm, null, Modifier.size(64.dp)
                    .background(WarmOrangeSoft, CircleShape).padding(14.dp), tint = accent)
                Text(alert.reminder.title, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(if (alert.reminder.isTest) {
                    "选择“我马上去打”会打开云之家并结束测试，不影响真实提醒。也可选择 5 分钟后再测。"
                } else if (alert.reminder.followUp) {
                    "点击“我马上去打”可再次打开云之家。未检测到打卡时，每 5 分钟弹窗提醒，不响铃。"
                } else "还没检测到${slot}打卡。点击“我马上去打”打开云之家，5 分钟后若仍未打卡，会再次弹窗，不响铃。",
                    fontSize = 15.sp, lineHeight = 23.sp, textAlign = TextAlign.Center)
                if (!alert.reminder.isTest && !OemCompat.canShowOverlay(LocalContext.current)) {
                    Text("要在其他应用上方看到打卡提醒，请在首页开启悬浮窗。", fontSize = 13.sp,
                        textAlign = TextAlign.Center, color = accent)
                }
                val status = when {
                    alert.muted -> "本次提醒已静音 · 按音量加恢复"
                    alert.mode == AlertMode.RING -> "本轮音量 ${alert.volume}%" +
                        (alarmLevel?.let { " · 系统闹钟 ${it.current}/${it.maximum}" } ?: "")
                    else -> alert.mode.label
                }
                Text(status, color = accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                if (!alert.muted && alert.mode == AlertMode.RING) {
                    val ctx = LocalContext.current
                    if (alert.canRaiseAlarm) {
                        val hint = if (alarmLevel != null && alarmLevel.current >= alarmLevel.maximum) {
                            "本轮和系统闹钟音量均已调至最大"
                        } else "再按音量加会调高系统闹钟音量，影响所有闹钟"
                        Text(hint, fontSize = 13.sp, textAlign = TextAlign.Center)
                    }
                    TextButton(onClick = { OemCompat.openSoundSettings(ctx) }) {
                        Text("调整系统闹钟音量")
                    }
                }
                if (!alert.muted && alert.mode != AlertMode.QUIET) {
                    Text("2 秒内连按 3 次音量减可停止响铃和振动", fontSize = 13.sp, textAlign = TextAlign.Center)
                }
                for (choice in ReminderChoice.entries) {
                    val primary = choice == ReminderChoice.GO
                    Button(
                        onClick = { choose(choice) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (primary) accent else WarmCard,
                            contentColor = if (primary) Color.White else WarmBrown,
                        ),
                    ) {
                        Text(choice.label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
