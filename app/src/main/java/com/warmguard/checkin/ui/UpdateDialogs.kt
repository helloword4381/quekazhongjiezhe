package com.warmguard.checkin.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.warmguard.checkin.update.UpdateManager
import com.warmguard.checkin.update.UpdateState

@Composable
fun UpdateHost(manager: UpdateManager) {
    val info by manager.updateInfo.collectAsState()
    val state by manager.updateState.collectAsState()
    val progress by manager.downloadProgress.collectAsState()

    when (state) {
        UpdateState.CHECKING -> {
            AlertDialog(
                onDismissRequest = { },
                containerColor = Color.White,
                title = { Text("检查更新", color = WarmBrown, fontWeight = FontWeight.Bold) },
                text = {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = WarmOrange,
                            strokeWidth = 3.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "正在检查最新版本…",
                            color = WarmBrown,
                            fontSize = 14.sp,
                        )
                    }
                },
                confirmButton = { },
            )
        }

        UpdateState.AVAILABLE -> {
            AlertDialog(
                onDismissRequest = { manager.ignore() },
                containerColor = Color.White,
                title = { Text("发现新版本", color = WarmBrown, fontWeight = FontWeight.Bold) },
                text = {
                    Column {
                        Text(
                            text = "新版本 v${info.versionName} 已发布",
                            color = WarmBrown,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "是否现在下载并安装？覆盖升级不会清除打卡记录和设置。",
                            color = WarmBrownSoft,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { manager.download() }) {
                        Text("下载更新", color = WarmOrange, fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { manager.ignore() }) {
                        Text("稍后再说", color = WarmBrownSoft)
                    }
                },
            )
        }

        UpdateState.DOWNLOADING -> {
            AlertDialog(
                onDismissRequest = { },
                containerColor = Color.White,
                title = { Text("正在下载新版本", color = WarmBrown, fontWeight = FontWeight.Bold) },
                text = {
                    Column {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.fillMaxWidth(),
                            color = WarmOrange,
                            trackColor = WarmOrangeSoft,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "$progress% · v${info.versionName}",
                            color = WarmBrownSoft,
                            fontSize = 13.sp,
                        )
                    }
                },
                confirmButton = { },
            )
        }

        UpdateState.DOWNLOADED -> {
            AlertDialog(
                onDismissRequest = { manager.postpone() },
                containerColor = Color.White,
                title = { Text("下载完成", color = WarmBrown, fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        text = "新版本 v${info.versionName} 已准备好，点击“立即安装”完成覆盖升级。",
                        color = WarmBrown,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = { manager.install() }) {
                        Text("立即安装", color = WarmOrange, fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { manager.discardDownload() }) {
                            Text("取消", color = WarmRed)
                        }
                        TextButton(onClick = { manager.postpone() }) {
                            Text("稍后安装", color = WarmBrownSoft)
                        }
                    }
                },
            )
        }

        else -> {}
    }
}
