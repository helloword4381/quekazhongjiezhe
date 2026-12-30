package com.warmguard.checkin.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.DayState
import com.warmguard.checkin.service.Reminder
import com.warmguard.checkin.util.OemCompat
import com.warmguard.checkin.util.TimeUtil
import java.time.LocalDateTime

data class PermState(
    val notificationAccess: Boolean,
    val notificationsEnabled: Boolean,
    val ignoringBattery: Boolean,
    val exactAlarm: Boolean,
    val listenerConnected: Boolean = false,
    val listenerFailed: Boolean = false,
    val fullScreen: Boolean = true,
    val overlay: Boolean = false,
    val reminderHigh: Boolean = false,
)

@Composable
fun HomeScreen(
    config: Config,
    dayState: DayState,
    now: LocalDateTime,
    perms: PermState,
    onRequestNotifPermission: () -> Unit,
    onRefreshPerms: () -> Unit,
) {
    val ctx = LocalContext.current
    val bDate = TimeUtil.businessDate(now, config.morningStart).toString()
    val st = if (dayState.date == bDate) dayState else DayState(date = bDate)

    val adj = TimeUtil.businessMinutes(now.toLocalTime(), config.morningStart)
    val morningDone = st.morningDone
    val eveningDone = st.eveningDone
    val clock = System.currentTimeMillis()
    val remaining = if (st.followUpUntil > clock) 0L else st.snoozeUntil - clock
    val enabled = config.watchEnabled && remaining <= 0L
    val morningPanicNow = enabled && !morningDone && !st.morningSilenced &&
        adj >= config.morningPanic && adj < config.morningPanicUntil
    val eveningPanicNow = enabled && !eveningDone && !st.eveningSilenced &&
        adj >= config.eveningPanic && adj < config.eveningPanicUntil

    val hint = when {
        !config.watchEnabled -> "守护已暂停，打开开关后我会继续守着你～"
        st.followUpSlot != null && remaining > 0L ->
            if (Reminder.scheduleSnooze(config, st, clock))
                "等待${st.followUpSlot.label}打卡，${(remaining + 999) / 1000} 秒后再检查，后续不响铃"
            else "等待${st.followUpSlot.label}打卡，本时段将在 5 分钟内结束"
        remaining > 0L -> "提醒已暂停，${(remaining + 999) / 1000} 秒后重新检查打卡状态"
        st.followUpSlot != null -> "尚未检测到${st.followUpSlot.label}打卡，后续每 5 分钟提醒一次，不响铃"
        !perms.notificationAccess -> "请开启通知使用权，才能读取打卡通知"
        perms.listenerFailed -> "已授权，监听暂未连接，请到应用设置重试连接"
        !perms.listenerConnected -> "已授权，等待系统连接通知监听服务"
        morningDone && eveningDone -> "今天的两次打卡都完成啦，安心休息吧～"
        morningPanicNow -> "还没上班打卡，正在努力提醒你……"
        eveningPanicNow -> "还没下班打卡，正在努力提醒你……"
        adj < config.morningStart -> "离上班打卡开始还有 ${diffText(adj, config.morningStart)}"
        !morningDone && adj <= config.morningEnd ->
            "正在守候上班打卡，截止 ${TimeUtil.fmt(config.morningEnd)}"
        morningDone && adj < config.eveningStart ->
            "上班已打卡，离下班打卡开始还有 ${diffText(adj, config.eveningStart)}"
        !eveningDone && adj >= config.eveningStart && adj <= config.eveningEnd ->
            "正在守候下班打卡，截止 ${TimeUtil.fmt(config.eveningEnd)}"
        morningDone && !eveningDone && adj >= config.eveningEnd && adj < config.eveningPanic ->
            "下班打卡已截止，${diffText(adj, config.eveningPanic)} 后开始提醒"
        else -> "守护进行中，收到打卡通知会自动记录"
    }

    val weekNames = arrayOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
    val weekday = weekNames[now.dayOfWeek.value - 1]

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(14.dp))

        // 顶部问候
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "今天也要好好的",
                    color = WarmBrown,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${now.monthValue} 月 ${now.dayOfMonth} 日 · $weekday",
                    color = WarmBrownSoft,
                    fontSize = 13.sp,
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = if (config.watchEnabled) WarmOrangeSoft else WarmLine,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (config.watchEnabled) WarmOrange else WarmBrownSoft),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when {
                            !config.watchEnabled -> "已暂停"
                            !perms.notificationAccess -> "未授权"
                            perms.listenerFailed -> "未连接"
                            !perms.listenerConnected -> "待连接"
                            else -> "守护中"
                        },
                        color = WarmBrown,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        // 上班 / 下班状态块
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SlotBlock(
                modifier = Modifier.weight(1f),
                label = "上班",
                done = morningDone,
                time = st.morningTime,
                range = "${TimeUtil.fmt(config.morningStart)} - ${TimeUtil.fmt(config.morningEnd)}",
                panic = morningPanicNow,
            )
            SlotBlock(
                modifier = Modifier.weight(1f),
                label = "下班",
                done = eveningDone,
                time = st.eveningTime,
                range = "${TimeUtil.fmt(config.eveningStart)} - ${TimeUtil.fmt(config.eveningEnd)}",
                panic = eveningPanicNow,
            )
        }

        Spacer(Modifier.height(14.dp))

        // 当前阶段提示
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = if (morningPanicNow || eveningPanicNow) WarmRedSoft else WarmCard,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FavoriteBorder,
                    contentDescription = null,
                    tint = if (morningPanicNow || eveningPanicNow) WarmRed else WarmOrange,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = hint,
                    color = WarmBrown,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        // 权限引导
        SectionTitle("让守护更稳一点")

        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            PermRow(
                title = "通知使用权",
                subtitle = "仅解析监控列表中应用的通知（必须）",
                ok = perms.notificationAccess,
                actionLabel = "去开启",
                onAction = { OemCompat.openNotificationAccess(ctx) },
            )
            PermRow(
                title = "通知权限",
                subtitle = "显示状态栏状态与打卡提醒",
                ok = perms.notificationsEnabled,
                actionLabel = "去开启",
                onAction = { onRequestNotifPermission() },
            )
            if (perms.notificationsEnabled && !perms.reminderHigh) {
                PermRow(
                    title = "未打卡提醒",
                    subtitle = "通知渠道已关闭或重要性偏低，可能无法弹出锁屏提醒。请开启并设为高重要性。",
                    ok = false,
                    actionLabel = "去设置",
                    onAction = { OemCompat.openReminderChannel(ctx) },
                )
            }
            PermRow(
                title = "悬浮窗（可选）",
                subtitle = "允许在其他应用上方显示首次和后续打卡提醒。关闭后，后台提醒可能只显示通知。",
                ok = perms.overlay,
                actionLabel = "去开启",
                onAction = { OemCompat.openOverlaySettings(ctx) },
            )
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                PermRow(
                    title = "全屏通知",
                    subtitle = "允许锁屏时弹出打卡提醒，关闭时可点通知操作",
                    ok = perms.fullScreen,
                    actionLabel = "去开启",
                    onAction = { OemCompat.openFullScreenSettings(ctx) },
                )
            }
            PermRow(
                title = "电池优化",
                subtitle = "加入白名单，避免后台被系统冻结",
                ok = perms.ignoringBattery,
                actionLabel = "去设置",
                onAction = { OemCompat.openBatteryOptimization(ctx) },
            )
            PermRow(
                title = "精确闹钟",
                subtitle = "深度休眠时也能准点检查上下班打卡",
                ok = perms.exactAlarm,
                actionLabel = "去开启",
                onAction = { OemCompat.openExactAlarmSettings(ctx) },
            )
            PermRow(
                title = "自启动 / 后台运行",
                subtitle = "${OemCompat.romLabel()} 需手动允许自启动，并在最近任务里锁定本应用",
                ok = null,
                actionLabel = "去设置",
                onAction = { OemCompat.openAutoStart(ctx) },
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SlotBlock(
    modifier: Modifier,
    label: String,
    done: Boolean,
    time: String?,
    range: String,
    panic: Boolean,
) {
    val bg = when {
        done -> WarmOrange
        panic -> WarmRedSoft
        else -> Color.White
    }
    val fg = if (done) Color.White else WarmBrown
    val sub = if (done) Color(0xFFFFEFE4) else WarmBrownSoft

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = bg,
        shadowElevation = if (done) 3.dp else 0.dp,
        border = if (done) null else BorderStroke(1.dp, WarmLine),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (done) Color.White else WarmBrownSoft,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = label,
                    color = fg,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (done) (time ?: "--:--") else "未打卡",
                color = fg,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = range,
                color = sub,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun PermRow(
    title: String,
    subtitle: String,
    ok: Boolean?,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onAction)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = WarmBrown, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(text = subtitle, color = WarmBrownSoft, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(8.dp))
        if (ok == true) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "已完成",
                tint = WarmGreen,
                modifier = Modifier.size(22.dp),
            )
        } else {
            Surface(
                shape = RoundedCornerShape(50),
                color = if (ok == false) WarmOrange else WarmCard,
            ) {
                Text(
                    text = actionLabel,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    color = if (ok == false) Color.White else WarmBrown,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

private fun diffText(from: Int, to: Int): String {
    val d = to - from
    if (d <= 0) return "0 分钟"
    val h = d / 60
    val m = d % 60
    return when {
        h > 0 && m > 0 -> "$h 小时 $m 分钟"
        h > 0 -> "$h 小时"
        else -> "$m 分钟"
    }
}
