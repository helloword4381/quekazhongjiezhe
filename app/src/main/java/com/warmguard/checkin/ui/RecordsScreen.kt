package com.warmguard.checkin.ui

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
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.warmguard.checkin.data.CheckInRecord
import com.warmguard.checkin.data.Slot

@Composable
fun RecordsScreen(
    records: List<CheckInRecord>,
    onClear: () -> Unit,
) {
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
                text = "开启守护后，收到云之家打卡通知会自动记录在这里",
                color = WarmBrownSoft,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    val groups = records
        .groupBy { it.businessDate }
        .toList()
        .sortedByDescending { it.first }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "打卡记录",
                    color = WarmBrown,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "清空",
                    color = WarmBrownSoft,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onClear)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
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
        border = androidx.compose.foundation.BorderStroke(1.dp, WarmLine),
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
                        text = "云之家通知识别",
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
