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
import androidx.compose.material3.AlertDialog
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
    onCheckUpdate: () -> Unit,
) {
    var timeField by remember { mutableStateOf<TimeField?>(null) }
    var editField by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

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
                    "仅震动" to SoundMode.SILENT,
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
                title = "提醒音量",
                valueText = "${config.volumePercent}%",
                value = config.volumePercent,
                range = 10..100,
            ) { onUpdate(config.copy(volumePercent = it)) }

            SwitchRow(
                title = "同时震动",
                subtitle = "提醒时循环强震动（每轮跟随响铃节奏），更容易注意到",
                checked = config.vibrate,
                onChange = { onUpdate(config.copy(vibrate = it)) },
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
                value = if (config.watchPackages.isEmpty()) "不限" else "${config.watchPackages.size} 个",
                onClick = { editField = "packages" },
            )
            ClickRow(
                title = "匹配关键词",
                value = "${config.keywords.size} 个",
                onClick = { editField = "keywords" },
            )
            Text(
                text = "默认监控云之家（com.kdweibo.client / com.kingdee.eas.ttalk）和微信（com.tencent.mm）。只要通知里出现关键词（如“打卡成功”）就会记录；如果通知文本含“云之家”，即使包名不在列表里也会识别。微信通知识别后不会清除原消息。",
                color = WarmBrownSoft,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }

        // ---------- 最近通知（调试） ----------
        SectionTitle("最近收到的通知")
        WhiteCard(modifier = Modifier.fillMaxWidth()) {
            val ctx = LocalContext.current
            val status = when {
                !config.watchEnabled -> "守护已暂停，请先开启打卡守护"
                !perms.notificationAccess -> "未授权通知使用权"
                !perms.listenerConnected -> "已授权，监听未连接。若持续未连接，请重新开关通知使用权。"
                else -> "监听已连接，以下仅显示最近 6 条新通知"
            }
            Text(status, color = WarmOrangeDeep, fontSize = 13.sp)
            if (config.watchEnabled && (!perms.notificationAccess || !perms.listenerConnected)) {
                TextButton(onClick = { OemCompat.openNotificationAccess(ctx) }) {
                    Text("打开通知使用权设置")
                }
            }
            if (debugNotices.isEmpty()) {
                Text(
                    text = "暂无新通知。连接后，可用一条普通微信通知测试。补扫的旧通知不显示在这里。",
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
                onClick = { confirmClear = true },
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
            hint = "每行一个包名，留空表示不限",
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

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = Color.White,
            title = { Text("清空打卡记录？", color = WarmBrown, fontWeight = FontWeight.Bold) },
            text = { Text("清空后历史记录无法恢复，今日的打卡状态不受影响。", color = WarmBrownSoft, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = {
                    onClearRecords()
                    confirmClear = false
                }) {
                    Text("清空", color = WarmRed, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("取消", color = WarmBrownSoft)
                }
            },
        )
    }
}

private fun formatClock(at: Long): String {
    return try {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
    } catch (e: Exception) {
        ""
    }
}
