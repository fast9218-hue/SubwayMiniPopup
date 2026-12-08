package com.example.subwayminipopup.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp

/** 앱 전체 색. 깊은 남색 바탕 + 카드 + 노선 색 포인트 */
object SubwayPalette {
    val Navy = Color(0xFF070B16)
    val NavyBottom = Color(0xFF0C1426)
    val Card = Color(0xFF121A2C)
    val CardHigh = Color(0xFF1A2440)
    val Line = Color(0xFF263042)
    val Hairline = Color(0x0FFFFFFF)
    val Text = Color(0xFFEEF2FA)
    val SubText = Color(0xFF9AA6BD)
    val Muted = Color(0xFF6B778C)
    val Blue = Color(0xFF4F8CFF)
    val Indigo = Color(0xFF6366F1)
    val Violet = Color(0xFF7C3AED)
    val Sky = Color(0xFF38BDF8)
    val SkyText = Color(0xFF7DD3FC)
    val Green = Color(0xFF34D399)
    val Amber = Color(0xFFFBBF24)
    val Red = Color(0xFFF87171)
    val Purple = Color(0xFFC084FC)

    val Background = Brush.verticalGradient(listOf(Navy, NavyBottom))
    val Hero = Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF4F46E5), Violet))
    val Mark = Brush.linearGradient(listOf(Color(0xFF3B82F6), Indigo))
}

private val SubwayColors = darkColorScheme(
    primary = SubwayPalette.Blue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = SubwayPalette.Sky,
    onSecondary = Color(0xFF04202E),
    secondaryContainer = SubwayPalette.CardHigh,
    onSecondaryContainer = SubwayPalette.Text,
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
    inverseSurface = SubwayPalette.Text,
    inverseOnSurface = SubwayPalette.Card,
    outline = Color(0xFF3B4A66),
    outlineVariant = SubwayPalette.Line,
    error = SubwayPalette.Red,
)

/** 제목은 굵고 촘촘하게, 본문은 그대로 */
private val SubwayTypography: Typography = Typography().let { t ->
    t.copy(
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.Black, letterSpacing = (-0.8).sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Black, letterSpacing = (-0.6).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
        bodyLarge = t.bodyLarge.copy(letterSpacing = 0.sp),
        bodyMedium = t.bodyMedium.copy(letterSpacing = 0.sp),
    )
}

/** [fontScale]: 앱 글자 크기 배율 (시스템 글자 크기 위에 추가로 곱해짐) */
@Composable
fun SubwayTheme(fontScale: Float, content: @Composable () -> Unit) {
    val base = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(base.density, base.fontScale * fontScale)) {
        MaterialTheme(colorScheme = SubwayColors, typography = SubwayTypography, content = content)
    }
}

fun parseLineColor(hex: String?, fallback: Color = SubwayPalette.Muted): Color = try {
    if (hex == null) fallback else Color(android.graphics.Color.parseColor(hex))
} catch (_: IllegalArgumentException) {
    fallback
}
