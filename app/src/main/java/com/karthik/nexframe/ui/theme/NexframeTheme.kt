package com.karthik.nexframe.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

val NexBlack = Color(0xFF000000)
val NexSurface = Color(0xFF0B0B12)
val NexSurfaceElevated = Color(0xFF141420)
val NexBorder = Color(0x26FFFFFF)
val NexPurple = Color(0xFF8B5CF6)
val NexCyan = Color(0xFF06B6D4)
val NexGreen = Color(0xFF10B981)
val NexAmber = Color(0xFFF59E0B)
val NexRed = Color(0xFFEF4444)
val NexTextPrimary = Color(0xFFFFFFFF)
val NexTextSecondary = Color(0xFF94A3B8)

val NexAccentGradient = Brush.horizontalGradient(listOf(NexPurple, NexCyan))
val NexAccentVerticalGradient = Brush.verticalGradient(listOf(NexPurple, NexCyan))

private val NexDarkColors = darkColorScheme(
    primary = NexPurple,
    secondary = NexCyan,
    background = NexBlack,
    surface = NexSurface,
    onPrimary = NexTextPrimary,
    onSecondary = NexTextPrimary,
    onBackground = NexTextPrimary,
    onSurface = NexTextPrimary
)

@Composable
fun NexframeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NexDarkColors,
        content = content
    )
}
