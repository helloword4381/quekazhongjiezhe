package com.warmguard.checkin.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// 暖心配色
val WarmOrange = Color(0xFFFF8A5B)
val WarmOrangeDeep = Color(0xFFF2703F)
val WarmOrangeSoft = Color(0xFFFFE3D2)
val WarmCream = Color(0xFFFFFBF6)
val WarmCard = Color(0xFFFFF3E9)
val WarmBrown = Color(0xFF4A3B32)
val WarmBrownSoft = Color(0xFF9C8B80)
val WarmGreen = Color(0xFF7FB48D)
val WarmRed = Color(0xFFE2725B)
val WarmRedSoft = Color(0xFFFFE5DF)
val WarmLine = Color(0xFFF0E4DA)

@Composable
fun GuardTheme(content: @Composable () -> Unit) {
    val colors = lightColorScheme(
        primary = WarmOrange,
        onPrimary = Color.White,
        primaryContainer = WarmOrangeSoft,
        onPrimaryContainer = WarmBrown,
        secondary = Color(0xFFF2B880),
        onSecondary = Color.White,
        background = WarmCream,
        onBackground = WarmBrown,
        surface = Color.White,
        onSurface = WarmBrown,
        surfaceVariant = WarmCard,
        onSurfaceVariant = WarmBrownSoft,
        outline = WarmLine,
    )
    MaterialTheme(colorScheme = colors, content = content)
}
