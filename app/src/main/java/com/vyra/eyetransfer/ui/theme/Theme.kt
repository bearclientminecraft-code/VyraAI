package com.vyra.eyetransfer.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object VyraColors {
    val Background = Color(0xFF0B0B0B)
    val Panel = Color(0xFF151515)
    val Border = Color(0xFF2B2B2B)
    val Accent = Color(0xFFD32F2F)
    /** Lighter accent for small text / icons on dark panels (>= 4.5:1). */
    val AccentText = Color(0xFFE35D5D)
    /** Very subtle red tint behind the selected navigation item. */
    val AccentSurface = Color(0xFF2A1515)
    /** Red that keeps >= 4.5:1 contrast for small text on the dark panels. */
    val ErrorText = Color(0xFFFF7A7A)
    val TextPrimary = Color(0xFFE8E8E8)
    val TextMuted = Color(0xFF8C8C8C)
}

private val Scheme = darkColorScheme(
    primary = VyraColors.Accent,
    onPrimary = Color.White,
    background = VyraColors.Background,
    onBackground = VyraColors.TextPrimary,
    surface = VyraColors.Panel,
    onSurface = VyraColors.TextPrimary,
    error = VyraColors.ErrorText
)

@Composable
fun VyraTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, content = content)
}
