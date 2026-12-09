package com.example.subwayminipopup.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp

/**
 * 앱 전체 색. 어두운 화면(깊은 남색 바탕) / 밝은 화면(흰 카드, 진한 글자) 두 벌.
 * [light]가 바뀌면 이 색을 쓰는 화면이 모두 다시 그려집니다. 팝업은 늘 어두운 색.
 */
object SubwayPalette {
    var light by mutableStateOf(false)

    private class Set(
        val navy: Color, val navyBottom: Color, val card: Color, val cardHigh: Color, val line: Color,
        val hairline: Color, val text: Color, val subText: Color, val muted: Color, val blue: Color,
        val indigo: Color, val violet: Color, val sky: Color, val skyText: Color, val green: Color,
        val amber: Color, val red: Color, val purple: Color, val outline: Color, val switchOff: Color,
        val switchOffThumb: Color, val redSoftText: Color,
    )

    private val DARK = Set(
        navy = Color(0xFF070B16), navyBottom = Color(0xFF0C1426), card = Color(0xFF121A2C), cardHigh = Color(0xFF1A2440),
        line = Color(0xFF263042), hairline = Color(0x0FFFFFFF), text = Color(0xFFEEF2FA), subText = Color(0xFF9AA6BD),
        muted = Color(0xFF6B778C), blue = Color(0xFF4F8CFF), indigo = Color(0xFF6366F1), violet = Color(0xFF7C3AED),
        sky = Color(0xFF38BDF8), skyText = Color(0xFF7DD3FC), green = Color(0xFF34D399), amber = Color(0xFFFBBF24),
        red = Color(0xFFF87171), purple = Color(0xFFC084FC), outline = Color(0xFF3B4A66), switchOff = Color(0xFF2C3753),
        switchOffThumb = Color(0xFF8C97AD), redSoftText = Color(0xFFFCA5A5),
    )

    /** 밝은 화면: 글자는 아주 진하게, 포인트 색은 흰 바탕에서 또렷한 진한 색으로 */
    private val LIGHT = Set(
        navy = Color(0xFFF4F6FA), navyBottom = Color(0xFFE9EEF6), card = Color(0xFFFFFFFF), cardHigh = Color(0xFFEEF2F8),
        line = Color(0xFFD5DCE8), hairline = Color(0x1A0B1220), text = Color(0xFF0B1220), subText = Color(0xFF3F4B5E),
        muted = Color(0xFF5B6678), blue = Color(0xFF1D4ED8), indigo = Color(0xFF4338CA), violet = Color(0xFF6D28D9),
        sky = Color(0xFF0369A1), skyText = Color(0xFF075985), green = Color(0xFF047857), amber = Color(0xFFB45309),
        red = Color(0xFFDC2626), purple = Color(0xFF7E22CE), outline = Color(0xFF94A3B8), switchOff = Color(0xFFCBD5E1),
        switchOffThumb = Color(0xFF64748B), redSoftText = Color(0xFFB91C1C),
    )

    private val c: Set get() = if (light) LIGHT else DARK

    val Navy: Color get() = c.navy
    val NavyBottom: Color get() = c.navyBottom
    val Card: Color get() = c.card
    val CardHigh: Color get() = c.cardHigh
    val Line: Color get() = c.line
    val Hairline: Color get() = c.hairline
    val Text: Color get() = c.text
    val SubText: Color get() = c.subText
    val Muted: Color get() = c.muted
    val Blue: Color get() = c.blue
    val Indigo: Color get() = c.indigo
    val Violet: Color get() = c.violet
    val Sky: Color get() = c.sky
    val SkyText: Color get() = c.skyText
    val Green: Color get() = c.green
    val Amber: Color get() = c.amber
    val Red: Color get() = c.red
    val Purple: Color get() = c.purple
    val Outline: Color get() = c.outline
    val SwitchOff: Color get() = c.switchOff
    val SwitchOffThumb: Color get() = c.switchOffThumb
    /** 빨간 바탕 위 글자 (끄기 버튼 등) */
    val RedSoftText: Color get() = c.redSoftText

    val Background: Brush get() = Brush.verticalGradient(listOf(Navy, NavyBottom))
    val Hero: Brush get() = Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF4F46E5), Color(0xFF7C3AED)))
    val Mark: Brush get() = Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF6366F1)))
}

private fun subwayColors(light: Boolean) = if (light) {
    lightColorScheme(
        primary = SubwayPalette.Blue,
        onPrimary = Color.White,
        primaryContainer = Color(0xFFDBEAFE),
        onPrimaryContainer = Color(0xFF1E3A8A),
        secondary = SubwayPalette.Sky,
        onSecondary = Color.White,
        secondaryContainer = SubwayPalette.CardHigh,
        onSecondaryContainer = SubwayPalette.Text,
        tertiary = SubwayPalette.Amber,
        onTertiary = Color.White,
        background = SubwayPalette.Navy,
        onBackground = SubwayPalette.Text,
        surface = SubwayPalette.Card,
        onSurface = SubwayPalette.Text,
        surfaceVariant = SubwayPalette.CardHigh,
        onSurfaceVariant = SubwayPalette.SubText,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = SubwayPalette.Card,
        surfaceContainer = SubwayPalette.Card,
        surfaceContainerHigh = SubwayPalette.CardHigh,
        surfaceContainerHighest = SubwayPalette.CardHigh,
        inverseSurface = Color(0xFF1E293B),
        inverseOnSurface = Color(0xFFF1F5F9),
        outline = SubwayPalette.Outline,
        outlineVariant = SubwayPalette.Line,
        error = SubwayPalette.Red,
    )
} else {
    darkColorScheme(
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
        outline = SubwayPalette.Outline,
        outlineVariant = SubwayPalette.Line,
        error = SubwayPalette.Red,
    )
}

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

/** [fontScale]: 앱 글자 크기 배율 (시스템 글자 크기 위에 추가로 곱해짐), [light]: 밝은 화면 */
@Composable
fun SubwayTheme(fontScale: Float, light: Boolean = false, content: @Composable () -> Unit) {
    val base = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(base.density, base.fontScale * fontScale)) {
        MaterialTheme(colorScheme = subwayColors(light), typography = SubwayTypography) {
            // 바탕이 투명한 화면에서도 기본 글자색이 검정이 되지 않게
            CompositionLocalProvider(LocalContentColor provides SubwayPalette.Text, content = content)
        }
    }
}

fun parseLineColor(hex: String?, fallback: Color = SubwayPalette.Muted): Color = try {
    if (hex == null) fallback else Color(android.graphics.Color.parseColor(hex))
} catch (_: IllegalArgumentException) {
    fallback
}
