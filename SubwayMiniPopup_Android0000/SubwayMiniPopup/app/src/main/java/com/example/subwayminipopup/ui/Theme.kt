package com.example.subwayminipopup.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

object SubwayPalette {
    val Navy = Color(0xFF0B1020)
    val Card = Color(0xFF141B2D)
    val CardHigh = Color(0xFF1B2440)
    val Line = Color(0xFF263042)
    val Text = Color(0xFFE8EDF7)
    val SubText = Color(0xFFA3AEC2)
    val Muted = Color(0xFF7C8798)
    val Blue = Color(0xFF60A5FA)
    val Sky = Color(0xFF38BDF8)
    val Green = Color(0xFF4ADE80)
    val Amber = Color(0xFFFBBF24)
    val Red = Color(0xFFF87171)
}

private val SubwayColors = darkColorScheme(
    primary = SubwayPalette.Blue,
    onPrimary = Color(0xFF06122B),
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = SubwayPalette.Sky,
    onSecondary = Color(0xFF04202E),
    secondaryContainer = Color(0xFF16324A),
    onSecondaryContainer = Color(0xFFD6F0FF),
    tertiary = SubwayPalette.Amber,
    onTertiary = Color(0xFF2B1B00),
    background = SubwayPalette.Navy,
    onBackground = SubwayPalette.Text,
    surface = SubwayPalette.Navy,
    onSurface = SubwayPalette.Text,
    surfaceVariant = SubwayPalette.CardHigh,
    onSurfaceVariant = SubwayPalette.SubText,
    surfaceContainerLowest = SubwayPalette.Navy,
    surfaceContainerLow = SubwayPalette.Card,
    surfaceContainer = SubwayPalette.Card,
    surfaceContainerHigh = SubwayPalette.CardHigh,
    surfaceContainerHighest = SubwayPalette.CardHigh,
    outline = Color(0xFF3B4A66),
    outlineVariant = SubwayPalette.Line,
    error = SubwayPalette.Red,
)

/** [fontScale]: 앱 글자 크기 배율 (시스템 글자 크기 위에 추가로 곱해짐) */
@Composable
fun SubwayTheme(fontScale: Float, content: @Composable () -> Unit) {
    val base = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(base.density, base.fontScale * fontScale)) {
        MaterialTheme(colorScheme = SubwayColors, typography = Typography(), content = content)
    }
}

fun parseLineColor(hex: String?, fallback: Color = SubwayPalette.Muted): Color = try {
    if (hex == null) fallback else Color(android.graphics.Color.parseColor(hex))
} catch (_: IllegalArgumentException) {
    fallback
}
