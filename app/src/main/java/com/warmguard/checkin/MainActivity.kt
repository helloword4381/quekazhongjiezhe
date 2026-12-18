package com.warmguard.checkin

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.warmguard.checkin.data.CheckInRecord
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.ConfigStore
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.data.DebugNotice
import com.warmguard.checkin.data.NoticeDebugStore
import com.warmguard.checkin.data.RecordStore
import com.warmguard.checkin.data.Slot
import com.warmguard.checkin.data.StateStore
import com.warmguard.checkin.service.CheckInNotificationListener
import com.warmguard.checkin.service.GuardService
import com.warmguard.checkin.service.Reminder
import com.warmguard.checkin.ui.GuardTheme
import com.warmguard.checkin.ui.HomeScreen
import com.warmguard.checkin.ui.PermState
import com.warmguard.checkin.ui.RecordsScreen
import com.warmguard.checkin.ui.SettingsScreen
import com.warmguard.checkin.ui.UpdateHost
import com.warmguard.checkin.ui.WarmBrownSoft
import com.warmguard.checkin.ui.WarmCream
import com.warmguard.checkin.ui.WarmOrange
import com.warmguard.checkin.ui.WarmOrangeSoft
import com.warmguard.checkin.ui.WarmRed
import com.warmguard.checkin.update.UpdateManager
import com.warmguard.checkin.util.Notifier
import com.warmguard.checkin.util.OemCompat
import com.warmguard.checkin.util.TimeUtil
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime

class MainActivity : ComponentActivity() {
    private var presented: Reminder? = null

    override fun onPostResume() {
        super.onPostResume()
        presentReminder()
    }

    private fun presentReminder() {
        val active = GuardService.reminder.value?.reminder
        if (active == null) {
            presented = null
        } else if (active != presented && lifecycle.currentState == Lifecycle.State.RESUMED) {
            presented = active
            startActivity(Intent(this, ReminderActivity::class.java))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        Notifier.ensureChannels(this)
        lifecycleScope.launch {
            GuardService.reminder.collect { presentReminder() }
        }
        setContent {
            GuardTheme {
                AppRoot()
            }
        }
    }
}

@Composable
fun AppRoot() {
    val ctx = LocalContext.current
    val store = remember { ConfigStore(ctx) }
    val updateManager = remember { UpdateManager.get(ctx) }

    var config by remember { mutableStateOf(store.load()) }
    var dayState by remember { mutableStateOf(DayState()) }
    var records by remember { mutableStateOf<List<com.warmguard.checkin.data.CheckInRecord>>(emptyList()) }
    var debugNotices by remember { mutableStateOf<List<DebugNotice>>(emptyList()) }
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    var tab by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    var perms by remember { mutableStateOf(PermState(false, false, false, false)) }

    // 每秒刷新时间与当日状态；权限状态每两秒刷新
    LaunchedEffect(Unit) {
        var i = 0
        while (true) {
            now = LocalDateTime.now()
            dayState = StateStore(ctx).load()
            if (i % 2 == 0) {
                perms = PermState(
                    notificationAccess = OemCompat.hasNotificationAccess(ctx),
                    listenerConnected = CheckInNotificationListener.connected,
                    notificationsEnabled = NotificationManagerCompat.from(ctx).areNotificationsEnabled(),
                    ignoringBattery = OemCompat.isIgnoringBatteryOptimizations(ctx),
                    exactAlarm = OemCompat.canScheduleExactAlarms(ctx),
                    fullScreen = OemCompat.canShowFullScreen(ctx),
                )
            }
            i++
            delay(1000L)
        }
    }

    // 记录页 / 设置页数据
    LaunchedEffect(tab) {
        while (true) {
            if (tab == 1) records = RecordStore(ctx).all()
            if (tab == 2) debugNotices = NoticeDebugStore.load(ctx)
            delay(2000L)
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    // 首次启动自动申请通知权限（Android 13+）
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // 启动时静默检查 GitHub 上的新版本
    LaunchedEffect(Unit) {
        updateManager.silentCheck()
    }

    // 开启守护时启动前台服务；关闭时停止并取消全部定时任务
    LaunchedEffect(perms.notificationAccess, config.watchEnabled) {
        if (config.watchEnabled) {
            GuardService.start(ctx)
        } else {
            GuardService.stop(ctx)
        }
    }

    // 给系统留出首次绑定时间，已授权但未连接时只请求一次，避免循环重绑。
    LaunchedEffect(perms.notificationAccess, perms.listenerConnected, config.watchEnabled) {
        if (config.watchEnabled && perms.notificationAccess && !perms.listenerConnected) {
            delay(2000L)
            if (OemCompat.hasNotificationAccess(ctx)) CheckInNotificationListener.reconnect(ctx)
        }
    }

    val updateConfig: (Config) -> Unit = { new ->
        store.save(new)
        config = new
        // 设置变更后立即重新评估并重排闹钟
        if (new.watchEnabled) GuardService.refresh(ctx) else GuardService.stop(ctx)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = WarmCream,
        bottomBar = {
            NavigationBar(containerColor = Color.White, tonalElevation = 0.dp) {
                val items = listOf(
                    Triple("首页", Icons.Rounded.Favorite, 0),
                    Triple("记录", Icons.Rounded.History, 1),
                    Triple("设置", Icons.Rounded.Settings, 2),
                )
                items.forEach { (label, icon, index) ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label, fontSize = 12.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = WarmOrange,
                            selectedTextColor = WarmOrange,
                            indicatorColor = WarmOrangeSoft,
                            unselectedIconColor = WarmBrownSoft,
                            unselectedTextColor = WarmBrownSoft,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (tab) {
                0 -> HomeScreen(
                    config = config,
                    dayState = dayState,
                    now = now,
                    perms = perms,
                    onRequestNotifPermission = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            OemCompat.openAppDetails(ctx)
                        }
                    },
                    onRefreshPerms = { },
                )
                1 -> RecordsScreen(
                    records = records,
                    onClear = { confirmClear = true },
                    onAddRecord = { slot, minutes, location ->
                        val nowLdt = LocalDateTime.now()
                        val cfgNow = store.load()
                        val h = minutes / 60
                        val m = minutes % 60
                        val timeText = "%02d:%02d".format(h, m)
                        val bDate = TimeUtil.businessDate(nowLdt, cfgNow.morningStart).toString()
                        RecordStore(ctx).add(
                            CheckInRecord(
                                id = System.currentTimeMillis(),
                                businessDate = bDate,
                                slot = slot,
                                timeText = timeText,
                                secondText = "$timeText:00",
                                location = location,
                                receivedAt = System.currentTimeMillis(),
                                packageName = "manual",
                                keyword = "手动录入",
                                rawText = "手动新增打卡记录",
                            )
                        )
                        val stateStore = StateStore(ctx)
                        var st = stateStore.load()
                        if (st.date != bDate) st = DayState(date = bDate)
                        st = when (slot) {
                            Slot.MORNING -> st.copy(
                                morningDone = true,
                                morningTime = timeText,
                                morningSilenced = false,
                                snoozeUntil = 0L,
                            )
                            Slot.EVENING -> st.copy(
                                eveningDone = true,
                                eveningTime = timeText,
                                eveningSilenced = false,
                                snoozeUntil = 0L,
                            )
                            Slot.OTHER -> st
                        }
                        stateStore.save(st)
                        dayState = st
                        records = RecordStore(ctx).all()
                        if (config.watchEnabled) GuardService.refresh(ctx) else GuardService.stop(ctx)
                    },
                )
                else -> SettingsScreen(
                    config = config,
                    perms = perms,
                    debugNotices = debugNotices,
                    appVersion = updateManager.currentVersionName(),
                    onUpdate = updateConfig,
                    onClearRecords = { confirmClear = true },
                    onTestReminder = { GuardService.testReminder(ctx) },
                    onCheckUpdate = { updateManager.checkManual() },
                )
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空记录并重置今日状态？") },
            text = { Text("所有打卡记录将被永久删除，今日打卡、停止提醒、静音和暂停状态都会重置。若守护已开启且正处于提醒时段，将立即提醒。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    dayState = RecordStore(ctx).clearAndReset(config)
                    records = emptyList()
                    NotificationManagerCompat.from(ctx).cancel(Notifier.ID_RECORD)
                    if (config.watchEnabled) GuardService.refresh(ctx) else GuardService.stop(ctx)
                }) { Text("清空并重置", color = WarmRed) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }

    UpdateHost(updateManager)
}
