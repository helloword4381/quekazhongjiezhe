package com.warmguard.checkin

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 锁屏上只显示提醒和两个操作，不能从此页进入打卡记录。 */
class ReminderActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                    ReminderPopup(alert) { choice ->
                        startService(GuardService.responseIntent(this, alert.reminder, choice))
                    }
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val down = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if ((down || keyCode == KeyEvent.KEYCODE_VOLUME_UP) && GuardService.reminder.value != null) {
            GuardService.volumeKey(this, down, event.eventTime, event.repeatCount > 0)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) return true
        return super.onKeyUp(keyCode, event)
    }
}

@Composable
private fun ReminderPopup(alert: AlertSession, choose: (ReminderChoice) -> Unit) {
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
                    "测试将在 30 秒后结束，不会改变打卡状态。选择“我马上去打”可结束测试，也可选择 5 分钟后再测。"
                } else "还没检测到${slot}打卡。选择马上去打后，本时段不再提醒，打卡成功后仍会记录。",
                    fontSize = 15.sp, lineHeight = 23.sp, textAlign = TextAlign.Center)
                val status = when {
                    alert.muted -> "本次提醒已静音"
                    alert.mode == AlertMode.RING -> "铃声与振动 · 本次音量 ${alert.volume}%"
                    else -> alert.mode.label
                }
                Text(status, color = accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                if (!alert.muted && alert.mode != AlertMode.QUIET) {
                    Text("2 秒内连按 3 次音量减可停止响铃和振动", fontSize = 13.sp, textAlign = TextAlign.Center)
                }
                for (choice in ReminderChoice.entries) {
                    val primary = choice == ReminderChoice.STOP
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
