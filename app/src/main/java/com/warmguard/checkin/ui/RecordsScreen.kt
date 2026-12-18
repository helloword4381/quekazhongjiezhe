package com.warmguard.checkin.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.warmguard.checkin.data.CheckInRecord
import com.warmguard.checkin.data.Slot
import com.warmguard.checkin.util.TimeUtil
import java.time.LocalTime

@Composable
fun RecordsScreen(
    records: List<CheckInRecord>,
    onClear: () -> Unit,
    onAddRecord: (Slot, Int, String) -> Unit,
) {
    var showAdd by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "打卡记录",
                color = WarmBrown,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = RoundedCornerShape(50),
                color = WarmOrange,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { showAdd = true },
            ) {
                Text(
                    text = "＋ 手动新增",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "清空",
                color = WarmBrownSoft,
                fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onClear)
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            )
        }

        if (records.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FavoriteBorder,
                    contentDescription = null,
                    tint = WarmOrangeSoft,
                    modifier = Modifier.size(64.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "还没有打卡记录",
                    color = WarmBrown,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "收到云之家打卡通知会自动记录在这里，也可以点右上角“＋ 手动新增”补录",
                    color = WarmBrownSoft,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 19.sp,
                )
            }
        } else {
            val groups = records
                .groupBy { it.businessDate }
                .toList()
                .sortedByDescending { it.first }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                groups.forEach { (date, list) ->
                    item(key = "d_$date") {
                        DateHeader(date = date, list = list)
                    }
                    items(list, key = { it.id }) { record ->
                        RecordRow(record)
                    }
                }
            }
        }
    }

    if (showAdd) {
        AddRecordDialog(
            onDismiss = { showAdd = false },
        ) { slot, minutes, location ->
            onAddRecord(slot, minutes, location)
            showAdd = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddRecordDialog(
    onDismiss: () -> Unit,
    onConfirm: (Slot, Int, String) -> Unit,
) {
    val nowTime = remember { LocalTime.now() }
    var slot by remember {
        mutableStateOf(if (nowTime.hour < 14) Slot.MORNING else Slot.EVENING)
    }
    var minutes by remember {
        mutableStateOf(nowTime.hour * 60 + nowTime.minute)
    }
    var location by remember { mutableStateOf("") }
    var pickTime by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            shape = RoundedCornerShape(28.dp),
            color = Color.White,
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = "手动新增打卡记录",
                    color = WarmBrown,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "补录用：保存后会同步更新今日状态，并停止对应时段的未打卡提醒。",
                    color = WarmBrownSoft,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )

                Spacer(Modifier.height(14.dp))
                Text(
                    text = "打卡时段",
                    color = WarmBrown,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(Slot.MORNING, Slot.EVENING).forEach { s ->
                        FilterChip(
                            selected = slot == s,
                            onClick = { slot = s },
                            label = { Text("${s.label}打卡", fontSize = 13.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = WarmOrange,
                                selectedLabelColor = Color.White,
                                containerColor = WarmCard,
                                labelColor = WarmBrown,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = WarmCard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { pickTime = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "打卡时间",
                            color = WarmBrown,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = TimeUtil.fmt(minutes),
                            color = WarmOrangeDeep,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it.take(60) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("打卡地点（可选）", color = WarmBrownSoft, fontSize = 13.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                )

                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消", color = WarmBrownSoft)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(slot, minutes, location.trim()) },
                        colors = ButtonDefaults.buttonColors(containerColor = WarmOrange),
                        shape = RoundedCornerShape(50),
                    ) {
                        Text("保存记录", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    if (pickTime) {
        TimePickDialog(
            title = "${slot.label}打卡时间",
            initialMinutes = minutes,
            onDismiss = { pickTime = false },
        ) { picked ->
            minutes = picked
            pickTime = false
        }
    }
}

@Composable
private fun DateHeader(date: String, list: List<CheckInRecord>) {
    val morning = list.firstOrNull { it.slot == Slot.MORNING }?.timeText
    val evening = list.firstOrNull { it.slot == Slot.EVENING }?.timeText
    val summary = buildList {
        if (morning != null) add("上班 $morning")
        if (evening != null) add("下班 $evening")
    }.joinToString(" · ")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, start = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = date,
            color = WarmBrown,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (summary.isNotBlank()) {
            Spacer(Modifier.width(10.dp))
            Text(text = summary, color = WarmBrownSoft, fontSize = 12.sp)
        }
    }
}

@Composable
private fun RecordRow(r: CheckInRecord) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, WarmLine),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(
                        when (r.slot) {
                            Slot.MORNING -> WarmOrangeSoft
                            Slot.EVENING -> Color(0xFFFFEDD8)
                            else -> WarmCard
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = r.slot.label,
                    color = WarmBrown,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${r.slot.label}打卡",
                    color = WarmBrown,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (r.location.isNotBlank()) {
                    Text(
                        text = r.location,
                        color = WarmBrownSoft,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                } else {
                    Text(
                        text = if (r.packageName == "manual") "手动新增" else "云之家通知识别",
                        color = WarmBrownSoft,
                        fontSize = 12.sp,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = r.secondText,
                color = WarmOrangeDeep,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
