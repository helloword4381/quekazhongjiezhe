package com.warmguard.checkin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.warmguard.checkin.data.Config
import com.warmguard.checkin.data.DebugNotice
import com.warmguard.checkin.data.SoundMode
import com.warmguard.checkin.service.ListenerRecovery
import com.warmguard.checkin.util.OemCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class TimeField(
    val label: String,
    val get: (Config) -> Int,
    val set: (Config, Int) -> Config,
) {
    M_START("上班打卡开始", { it.morningStart }, { c, v -> c.copy(morningStart = v) }),
    M_END("上班打卡截止", { it.morningEnd }, { c, v -> c.copy(morningEnd = v) }),
    M_PANIC("上班未打卡提醒", { it.morningPanic }, { c, v -> c.copy(morningPanic = v) }),
    M_PANIC_UNTIL("上班提醒截止", { it.morningPanicUntil }, { c, v -> c.copy(morningPanicUntil = v) }),
    E_START("下班打卡开始", { it.eveningStart }, { c, v -> c.copy(eveningStart = v) }),
    E_END("下班打卡截止", { it.eveningEnd }, { c, v -> c.copy(eveningEnd = v) }),
    E_PANIC("下班未打卡提醒", { it.eveningPanic }, { c, v -> c.copy(eveningPanic = v) }),
    E_PANIC_UNTIL("下班提醒截止", { it.eveningPanicUntil }, { c, v -> c.copy(eveningPanicUntil = v) }),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    config: Config,
    perms: PermState,
    debugNotices: List<DebugNotice>,
    appVersion: String,
    onUpdate: (Config) -> Unit,
    onClearRecords: () -> Unit,
    onTestReminder: () -> Unit,
    onCheckUpdate: () -> Unit,
) {
    var timeField by remember { mutableStateOf<TimeField?>(null) }
    var editField by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(14.dp))
        Text(
            text = "设置",
            color = WarmBrown,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "按自己的节奏来，怎么舒服怎么设",
            color = WarmBrownSoft,
            fontSize = 13.sp,
        )

        SectionTitle("提醒测试")
        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            ClickRow(
                title = "手动测试提醒",
                value = "立即测试",
                onClick = onTestReminder,
            )
            Text(
                "测试持续 30 秒。点“我马上去打”打开云之家并结束测试，点“5分钟后通知我”可再测一次。测试不改变打卡状态，也不会启动循环提醒。",
                color = WarmBrown, fontSize = 13.sp, lineHeight = 19.sp,
            )
        }

        // ---------- 时间 ----------
        SectionTitle("打卡时间窗口")
        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            Text("上午 · 上班", color = WarmOrangeDeep, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            TimeField.values().filter { it.name.startsWith("M_") }.forEach { f ->
                TimeRow(title = f.label, minutes = f.get(config)) { timeField = f }
            }
            Spacer(Modifier.height(6.dp))
            Text("下午 · 下班", color = WarmOrangeDeep, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            TimeField.values().filter { it.name.startsWith("E_") }.forEach { f ->
                TimeRow(title = f.label, minutes = f.get(config)) { timeField = f }
            }
        }

        // ---------- 提醒 ----------
        SectionTitle("提醒方式")
        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            SliderRow(
                title = "每轮响铃时长",
                valueText = "${config.ringDurationSec} 秒",
                value = config.ringDurationSec,
                range = 3..60,
            ) { onUpdate(config.copy(ringDurationSec = it)) }

            SliderRow(
                title = "两轮之间静默",
                valueText = "${config.ringRestSec} 秒",
                value = config.ringRestSec,
                range = 0..60,
            ) { onUpdate(config.copy(ringRestSec = it)) }

            Spacer(Modifier.height(6.dp))
            Text(
                text = "提醒声音",
                color = WarmBrown,
                fontSize = 15.sp,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "闹钟" to SoundMode.ALARM,
                    "铃声" to SoundMode.RINGTONE,
                    "蜂鸣" to SoundMode.BEEP,
                ).forEach { (label, mode) ->
                    FilterChip(
                        selected = config.soundMode == mode,
                        onClick = { onUpdate(config.copy(soundMode = mode)) },
                        label = { Text(label, fontSize = 13.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = WarmOrange,
                            selectedLabelColor = Color.White,
                            containerColor = WarmCard,
                            labelColor = WarmBrown,
                        ),
                    )
                }
            }

            SliderRow(
                title = "初始提醒音量",
                valueText = "${config.volumePercent}%",
                value = config.volumePercent,
                range = 10..100,
            ) { onUpdate(config.copy(volumePercent = it)) }

            val ctx = LocalContext.current
            ClickRow(
                title = "系统闹钟音量",
                value = "前往调整",
                onClick = { OemCompat.openSoundSettings(ctx) },
            )
            Text(
                text = "静音时只弹窗，振动时弹窗并振动，铃声模式下同时响铃。音量键只调节本轮音量，下一轮恢复初始值。达到 100% 后再按音量加会调高系统闹钟音量，影响所有闹钟。2 秒内连按 3 次音量减可停止本次响铃和振动，按音量加恢复。",
                color = WarmBrown,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        }

        // ---------- 监控 ----------
        SectionTitle("监控与保活")
        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            SwitchRow(
                title = "开启打卡守护",
                subtitle = "关闭后不再记录，也不会响铃提醒",
                checked = config.watchEnabled,
                onChange = { onUpdate(config.copy(watchEnabled = it)) },
            )
            Text(
                text = "定时检查：每天到点由系统闹钟唤醒并读取本地记录，平时不做后台轮询，更省电。",
                color = WarmBrownSoft,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(vertical = 6.dp),
            )
            SwitchRow(
                title = "清除云之家原通知",
                subtitle = "识别成功后把原打卡通知从状态栏移除",
                checked = config.cancelOriginal,
                onChange = { onUpdate(config.copy(cancelOriginal = it)) },
            )
            SwitchRow(
                title = "记录后发确认通知",
                subtitle = "记录成功时弹出一条“已记录”提示",
                checked = config.confirmNotification,
                onChange = { onUpdate(config.copy(confirmNotification = it)) },
            )
            SwitchRow(
                title = "开机自动启动",
                subtitle = "需要系统允许本应用自启动",
                checked = config.autoStart,
                onChange = { onUpdate(config.copy(autoStart = it)) },
            )
        }

        // ---------- 识别规则 ----------
        SectionTitle("识别规则")
        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            ClickRow(
                title = "监控的应用包名",
                value = if (config.watchPackages.isEmpty()) "未选择应用" else "${config.watchPackages.size} 个",
                onClick = { editField = "packages" },
            )
            ClickRow(
                title = "匹配关键词",
                value = "${config.keywords.size} 个",
                onClick = { editField = "keywords" },
            )
            Text(
                text = "仅解析列表中应用的通知，匹配到关键词后记录打卡。默认包含云之家（com.kdweibo.client / com.kingdee.eas.ttalk）和微信（com.tencent.mm）。移除应用会清除它的通知原文，保留打卡记录。",
                color = WarmBrownSoft,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }

        // ---------- 最近通知（调试） ----------
        SectionTitle("监控应用的最近通知")
        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            val ctx = LocalContext.current
            val status = when {
                !config.watchEnabled -> "守护已暂停，请先开启打卡守护"
                config.watchPackages.isEmpty() -> "未选择监控应用，无法自动识别打卡"
                !perms.notificationAccess -> "未授权通知使用权"
                perms.listenerFailed -> "已授权，自动重连未成功。可重试连接，并检查系统是否允许自启动和后台运行。"
                !perms.listenerConnected -> "已授权，正在自动连接通知监听服务…"
                else -> "监听已连接，仅保留监控应用最近 6 条新通知的摘要"
            }
            Text(status, color = WarmOrangeDeep, fontSize = 13.sp)
            if (config.watchEnabled && (!perms.notificationAccess || !perms.listenerConnected)) {
                if (perms.notificationAccess && perms.listenerFailed) {
                    TextButton(onClick = { ListenerRecovery.ensure(ctx, retryFailed = true) }) {
                        Text("重试连接")
                    }
                }
                TextButton(onClick = { OemCompat.openNotificationAccess(ctx) }) {
                    Text("打开通知使用权设置")
                }
            }
            if (debugNotices.isEmpty()) {
                Text(
                    text = "暂无新通知。可用列表中的应用发送一条通知测试。补扫的旧通知不显示在这里。",
                    color = WarmBrownSoft,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            } else {
                debugNotices.forEach { n ->
                    Column(modifier = Modifier.padding(vertical = 6.dp)) {
                        Text(
                            text = "${n.pkg} · ${formatClock(n.at)}",
                            color = WarmBrownSoft,
                            fontSize = 11.sp,
                        )
                        if (n.result.isNotBlank()) {
                            Text(n.result, color = WarmOrangeDeep, fontSize = 12.sp)
                        }
                        Text(
                            text = n.title.ifBlank { "(无标题)" },
                            color = WarmBrown,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (n.text.isNotBlank()) {
                            Text(
                                text = n.text,
                                color = WarmBrownSoft,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }
        }

        // ---------- 版本与更新 ----------
        SectionTitle("版本与更新")
        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            ClickRow(
                title = "检查更新",
                value = "v$appVersion",
                onClick = onCheckUpdate,
            )
            Text(
                text = "启动应用时会自动检查 GitHub 仓库上的新版本；下载后点击安装即可覆盖升级，不会清除打卡记录与设置。",
                color = WarmBrownSoft,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }

        // ---------- 数据 ----------
        SectionTitle("数据")
        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            ClickRow(
                title = "清空全部打卡记录",
                value = "清空",
                onClick = onClearRecords,
            )
        }

        Spacer(Modifier.height(28.dp))
    }

    // ---------- 弹窗 ----------
    timeField?.let { f ->
        TimePickDialog(
            title = f.label,
            initialMinutes = f.get(config),
            onDismiss = { timeField = null },
        ) { picked ->
            val original = f.get(config)
            var v = picked
            // “次日”时间（>= 1440）在时间选择器里只显示 0..1439，凌晨的小时数要加回 1440
            if (original >= 1440 && picked < 720) v = picked + 1440
            onUpdate(f.set(config, v))
            timeField = null
        }
    }

    when (editField) {
        "packages" -> EditTextDialog(
            title = "监控的应用包名",
            initial = config.watchPackages.joinToString("\n"),
            hint = "每行一个包名，留空则不监控任何应用",
            onDismiss = { editField = null },
        ) { raw ->
            val set = raw.split('\n', ',', '，', ' ', ';')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .toSet()
            onUpdate(config.copy(watchPackages = set))
            editField = null
        }
        "keywords" -> EditTextDialog(
            title = "匹配关键词",
            initial = config.keywords.joinToString("\n"),
            hint = "每行一个关键词，例如：打卡成功",
            onDismiss = { editField = null },
        ) { raw ->
            val set = raw.split('\n', ',', '，', ';')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .toSet()
            onUpdate(config.copy(keywords = set))
            editField = null
        }
    }

}

private fun formatClock(at: Long): String {
    return try {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
    } catch (e: Exception) {
        ""
    }
}
