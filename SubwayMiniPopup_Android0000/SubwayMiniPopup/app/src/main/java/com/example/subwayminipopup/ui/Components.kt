@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.example.subwayminipopup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.subwayminipopup.data.DestinationAlertLevel
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState
import com.example.subwayminipopup.location.FastTransferGuide
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ───────────────────────── 기본 부품 ─────────────────────────

/** 호선 배지. 예: 초록 원 안에 "2", 빨간 알약 안에 "신분" */
@Composable
fun LineBadge(family: String, colorHex: String, size: Dp = 26.dp) {
    val label = StationRepository.familyShortLabel(family)
    Box(
        modifier = Modifier
            .heightIn(min = size)
            .widthIn(min = size)
            .clip(RoundedCornerShape(size / 2))
            .background(parseLineColor(colorHex))
            .padding(horizontal = if (label.length > 1) (size.value * 0.28f).dp else 0.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = Color.White,
            fontWeight = FontWeight.ExtraBold,
            fontSize = (size.value * 0.5f).sp,
            maxLines = 1,
        )
    }
}

/**
 * 한 줄 글자. 칸보다 길면 '…'로 자르지 않고 글씨를 줄여서 다 보여줌
 * (예: 동대문역사문화공원, 신대방삼거리)
 */
@Composable
fun FitText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    textAlign: TextAlign? = null,
    minScale: Float = 0.5f,
) {
    var scale by remember(text, style.fontSize) { mutableFloatStateOf(1f) }
    var ready by remember(text, style.fontSize) { mutableStateOf(false) }
    Text(
        text,
        modifier = modifier.drawWithContent { if (ready) drawContent() },
        style = style.copy(fontSize = style.fontSize * scale),
        color = color,
        textAlign = textAlign,
        maxLines = 1,
        softWrap = false,
        onTextLayout = { r ->
            if (r.didOverflowWidth && scale > minScale) scale = (scale * 0.9f).coerceAtLeast(minScale) else ready = true
        },
    )
}

/** 카드: 왼쪽 색 막대 + 제목 (+ 오른쪽 버튼) */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    accent: Color = SubwayPalette.Blue,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = SubwayPalette.Card),
        border = BorderStroke(1.dp, SubwayPalette.Hairline),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(4.dp).height(20.dp).clip(RoundedCornerShape(2.dp)).background(accent))
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                trailing?.invoke()
            }
            content()
        }
    }
}

/** 얇은 구분선 */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(SubwayPalette.Hairline))
}

@Composable
fun subwaySwitchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = SubwayPalette.Blue,
    checkedBorderColor = SubwayPalette.Blue,
    uncheckedThumbColor = SubwayPalette.SwitchOffThumb,
    uncheckedTrackColor = SubwayPalette.SwitchOff,
    uncheckedBorderColor = SubwayPalette.SwitchOff,
)

@Composable
fun SettingSwitch(title: String, desc: String?, checked: Boolean, divider: Boolean = true, onChange: (Boolean) -> Unit) {
    Column {
        if (divider) Hairline()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onChange(!checked) }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (desc != null) Text(desc, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = onChange, colors = subwaySwitchColors())
        }
    }
}

/** 둘~셋 중 하나 고르는 막대 (예: 1·2·3정거장 전) */
@Composable
fun SegmentedControl(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SubwayPalette.CardHigh)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (on) SubwayPalette.Blue else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(vertical = 11.dp),
                contentAlignment = Alignment.Center,
            ) {
                FitText(
                    label,
                    MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (on) Color.White else SubwayPalette.SubText,
                    minScale = 0.55f,
                )
            }
        }
    }
}

/** 점 + 글자 알약 (예: ● 실시간) */
@Composable
fun StatusPill(color: Color, label: String) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, color = color, style = MaterialTheme.typography.labelLarge)
    }
}

/** 앱 표시: 둥근 사각 안의 지하철 앞모습 */
@Composable
fun BrandMark(size: Dp = 46.dp) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.33f))
            .background(SubwayPalette.Mark),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.58f)) {
            val u = this.size.width / 108f
            val p = Path().apply {
                fillType = PathFillType.EvenOdd
                addRoundRect(RoundRect(30 * u, 18 * u, 78 * u, 76 * u, CornerRadius(12 * u)))
                addRoundRect(RoundRect(38 * u, 30 * u, 70 * u, 52 * u, CornerRadius(4 * u)))
                addOval(androidx.compose.ui.geometry.Rect(39 * u, 59 * u, 49 * u, 69 * u))
                addOval(androidx.compose.ui.geometry.Rect(59 * u, 59 * u, 69 * u, 69 * u))
            }
            drawPath(p, Color.White)
            drawLine(Color.White, Offset(40 * u, 80 * u), Offset(32 * u, 92 * u), 6 * u, StrokeCap.Round)
            drawLine(Color.White, Offset(68 * u, 80 * u), Offset(76 * u, 92 * u), 6 * u, StrokeCap.Round)
        }
    }
}

fun alertColor(level: DestinationAlertLevel): Color = when (level) {
    DestinationAlertLevel.APPROACHING, DestinationAlertLevel.APPROACHING_TRANSFER -> SubwayPalette.Amber
    DestinationAlertLevel.AT_TRANSFER -> SubwayPalette.Sky
    DestinationAlertLevel.ARRIVED -> SubwayPalette.Green
    DestinationAlertLevel.PASSED, DestinationAlertLevel.WRONG_DIRECTION -> SubwayPalette.Red
    DestinationAlertLevel.NONE -> SubwayPalette.Text
}

/** 알림 문구 띠 (색 배경) */
@Composable
fun AlertBanner(text: String, color: Color) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(text, style = MaterialTheme.typography.titleLarge, color = color)
    }
}

// ───────────────────────── 실시간 전광판 ─────────────────────────

/** 앱 화면의 실시간 전광판: 역 표지판 모양 + 남은 역/시간/도착 + 환승 안내 */
@Composable
fun LiveBoard(s: SubwayRouteState, repo: StationRepository) {
    val lineColor = parseLineColor(s.lineColorHex)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (s.isBus) {
                BusBadge(s.shortLine, s.lineColorHex, 30.dp)
                Spacer(Modifier.width(10.dp))
            } else if (s.shortLine.isNotEmpty()) {
                LineBadge(s.shortLine, s.lineColorHex, 30.dp)
                Spacer(Modifier.width(10.dp))
            }
            Text(
                s.directionLabel + if (s.directionGuessed) " (추정)" else "",
                style = MaterialTheme.typography.titleMedium,
                color = SubwayPalette.SubText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val (dot, label) = when {
                s.isMotionCounted -> SubwayPalette.Purple to "정차 셈"
                s.isEstimated -> SubwayPalette.Purple to "추정"
                s.isSignalWeak -> SubwayPalette.Amber to "신호 약함"
                s.isOutOfRange -> SubwayPalette.Amber to if (s.isBus) "노선 밖" else "역 밖"
                s.isBus && s.busWaiting -> SubwayPalette.Sky to "기다리는 중"
                else -> SubwayPalette.Green to "실시간"
            }
            StatusPill(dot, label)
        }

        StationSign(s, lineColor)

        val dest = s.destinationName
        when {
            s.alertLevel != DestinationAlertLevel.NONE && s.statusMessage.isNotEmpty() ->
                AlertBanner(s.statusMessage, alertColor(s.alertLevel))
            dest != null && s.remainingStops != null -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${dest}까지" + if (s.isEstimated) " (추정)" else "",
                        style = MaterialTheme.typography.titleMedium,
                        color = SubwayPalette.SubText,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatTile("${s.remainingStops}", s.stopUnit, if (s.isBus) "남은 정거장" else "남은 역", Modifier.weight(1f))
                        StatTile(s.remainingMinutes?.toString() ?: "-", "분", "남은 시간", Modifier.weight(1f))
                        StatTile(s.etaText ?: "--:--", null, "도착 예정", Modifier.weight(1f))
                    }
                }
            }
            s.statusMessage.isNotEmpty() ->
                Text(s.statusMessage, style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText)
        }
        if (s.isBus && s.alertLevel == DestinationAlertLevel.NONE && s.statusMessage.isNotEmpty() && dest != null && s.remainingStops != null) {
            Text(s.statusMessage, style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText)
        }

        val tStation = s.nextTransferStation
        val tLine = s.nextTransferLine
        if (dest != null && tStation != null && tLine != null && (s.stopsToTransfer ?: 0) > 0) {
            TransferRow(
                head = "${s.stopsToTransfer}역 후 $tStation",
                family = tLine,
                colorHex = repo.familyColor(tLine),
                sub = listOfNotNull(s.nextTransferBound, s.fastTransferDoor?.let { "빠른환승 $it" }).joinToString(" · "),
            )
        }
        s.quickExit?.let { InfoLine("🚪", "빠른 하차", it, SubwayPalette.Sky) }
        s.lastTrainNote?.let { InfoLine("🌙", "막차", it.removePrefix("🌙 ").removePrefix("⚠️ "), if (s.lastTrainUrgent) SubwayPalette.Red else SubwayPalette.Amber) }
        if (s.isMotionCounted) {
            Text(
                "🧭 지하라 GPS가 안 잡혀서, 열차가 선 횟수로 역을 세고 있어요. 내리기 전에 역 이름을 꼭 확인하세요.",
                style = MaterialTheme.typography.bodyLarge,
                color = SubwayPalette.SubText,
            )
        }
    }
}

/** 아이콘 + 작은 제목 + 큰 내용 한 줄 (빠른 하차, 막차 등) */
@Composable
fun InfoLine(icon: String, title: String, text: String, accent: Color) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(accent.copy(alpha = 0.12f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(icon, fontSize = 24.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = accent)
            Text(text, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = SubwayPalette.Text)
        }
    }
}

/** 역 표지판: 이전역 ○──◉──○ 다음역, 선 위에 진행 정도 */
@Composable
private fun StationSign(s: SubwayRouteState, lineColor: Color) {
    val progress = if (s.isPreviewMode) 0f else (s.progressPercent / 100f).coerceIn(0f, 1f)
    val hasPrev = s.prevStation != null
    val hasNext = s.nextStation != null
    val track = SubwayPalette.Line
    val card = SubwayPalette.Card
    val prevRing = SubwayPalette.Muted
    val nextRing = SubwayPalette.SkyText
    val curName = s.currentStation?.name ?: if (s.isOutOfRange) "역 밖" else "탐색 중"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.fillMaxWidth().height(52.dp)) {
            val y = size.height / 2
            val x0 = size.width * 0.14f
            val x1 = size.width * 0.5f
            val x2 = size.width * 0.86f
            val w = 6.dp.toPx()
            drawLine(track, Offset(if (hasPrev) x0 else x1, y), Offset(if (hasNext) x2 else x1, y), w, StrokeCap.Round)
            val start = if (hasPrev) x0 else x1
            val end = if (hasNext) x1 + (x2 - x1) * progress else x1
            if (end > start) drawLine(lineColor, Offset(start, y), Offset(end, y), w, StrokeCap.Round)
            fun ring(x: Float, outer: Float, width: Float, color: Color) {
                drawCircle(card, outer, Offset(x, y))
                drawCircle(color, outer - width / 2, Offset(x, y), style = Stroke(width))
            }
            if (hasPrev) ring(x0, 10.dp.toPx(), 4.5.dp.toPx(), prevRing)
            if (hasNext) ring(x2, 10.dp.toPx(), 4.5.dp.toPx(), nextRing)
            drawCircle(lineColor.copy(alpha = 0.2f), 25.dp.toPx(), Offset(x1, y))
            ring(x1, 18.dp.toPx(), 7.dp.toPx(), lineColor)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(0.28f), contentAlignment = Alignment.Center) {
                FitText(
                    s.prevStation?.name ?: "",
                    MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                    color = SubwayPalette.Muted, textAlign = TextAlign.Center,
                )
            }
            Box(Modifier.weight(0.44f), contentAlignment = Alignment.Center) {
                FitText(
                    curName,
                    MaterialTheme.typography.headlineMedium,
                    color = if (s.isPreviewMode) SubwayPalette.Blue else SubwayPalette.Text,
                    textAlign = TextAlign.Center,
                    minScale = 0.45f,
                )
            }
            Box(Modifier.weight(0.28f), contentAlignment = Alignment.Center) {
                FitText(
                    s.nextStation?.name ?: if (s.currentStation != null && s.directionLabel.contains("확인")) "?" else "",
                    MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                    color = SubwayPalette.SkyText, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** 큰 숫자 칸 (예: 13역 / 남은 역) */
@Composable
fun StatTile(value: String, unit: String?, label: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(SubwayPalette.CardHigh)
            .padding(horizontal = 6.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            FitText(value, MaterialTheme.typography.headlineMedium, color = SubwayPalette.Text, minScale = 0.55f)
            if (unit != null) {
                Text(
                    unit,
                    style = MaterialTheme.typography.titleSmall,
                    color = SubwayPalette.Text,
                    modifier = Modifier.padding(start = 2.dp, bottom = 3.dp),
                )
            }
        }
        FitText(label, MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText, minScale = 0.6f)
    }
}

/** 환승 안내 띠: [환승] 11역 후 신논현 (신분) · 광교 방면 */
@Composable
fun TransferRow(head: String, family: String, colorHex: String, sub: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SubwayPalette.Sky.copy(alpha = 0.09f))
            .border(1.dp, SubwayPalette.Sky.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("환승", style = MaterialTheme.typography.titleSmall, color = SubwayPalette.Sky, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    head,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                LineBadge(family, colorHex, 22.dp)
            }
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
        }
    }
}

// ───────────────────────── 경로 ─────────────────────────

/** 경로 미리보기: 노선 색 선 위에 승차·환승역을 점으로 */
@Composable
fun RouteTimeline(plan: RoutePlan, repo: StationRepository) {
    val card = SubwayPalette.Card
    Column {
        plan.segments.forEachIndexed { i, seg ->
            val color = parseLineColor(seg.colorHex)
            val isTransfer = i > 0 || plan.startsWithTransfer
            val door = if (i > 0) {
                val prev = plan.segments[i - 1]
                FastTransferGuide.fastDoor(
                    prev.to.name, prev.shortLine, repo.travelDirection(prev.stations[prev.stations.size - 2], prev.to, 1), seg.shortLine,
                )
            } else null
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(
                    Modifier
                        .width(24.dp)
                        .fillMaxHeight()
                        .drawBehind {
                            val cx = size.width / 2
                            val top = 14.dp.toPx()
                            drawLine(color, Offset(cx, top), Offset(cx, size.height + 2.dp.toPx()), 4.dp.toPx(), StrokeCap.Round)
                            drawCircle(card, 9.dp.toPx(), Offset(cx, top))
                            drawCircle(color, 7.dp.toPx(), Offset(cx, top), style = Stroke(4.dp.toPx()))
                        }
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).padding(bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            seg.from.name,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(if (isTransfer) "환승" else "승차", style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
                        Spacer(Modifier.width(8.dp))
                        LineBadge(seg.shortLine, seg.colorHex, 22.dp)
                    }
                    Text(
                        "${seg.boundLabel} · ${seg.stops}역 · ${(seg.seconds + 59) / 60}분",
                        style = MaterialTheme.typography.bodyLarge,
                        color = SubwayPalette.SubText,
                    )
                    if (door != null) {
                        Text(
                            "빠른환승 $door",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SubwayPalette.Sky,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(SubwayPalette.Sky.copy(alpha = 0.1f))
                                .padding(horizontal = 9.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }
        val eta = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(System.currentTimeMillis() + plan.totalSeconds * 1000L))
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .width(24.dp)
                    .height(28.dp)
                    .drawBehind { drawCircle(Color.White, 8.dp.toPx(), Offset(size.width / 2, 14.dp.toPx())) }
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${plan.destination?.cleanName ?: ""} 도착", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.width(8.dp))
                    Text(eta, style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText)
                }
                Text(
                    "${plan.totalStops}역 · 환승 ${plan.transfers}회 · 약 ${plan.totalMinutes}분",
                    style = MaterialTheme.typography.bodyLarge,
                    color = SubwayPalette.SubText,
                )
            }
        }
    }
}

// ───────────────────────── 설정 화면 부품 ─────────────────────────

/** 설정 화면에서 보는 팝업 미리보기 (실제 팝업과 같은 모양·비율) */
@Composable
fun PopupPreview(scale: Float, alpha: Int) {
    val a = alpha / 100f
    val green = Color(0xFF00A84D)
    fun s(v: Float) = (v * scale).sp
    fun d(v: Float) = (v * scale).dp
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF8DA6C7), Color(0xFFD9C8BA))))
            .padding(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .clip(RoundedCornerShape(d(22f)))
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(Color(0xFF161E33).copy(alpha = 0.96f * a), Color(0xFF0C1220).copy(alpha = 0.96f * a))
                    )
                )
                .border(1.dp, Color.White.copy(alpha = 0.12f * a), RoundedCornerShape(d(22f)))
                .padding(horizontal = d(13f), vertical = d(11f)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(green.copy(alpha = a))
                        .padding(horizontal = d(9f), vertical = d(3f))
                ) {
                    Text("2호선 ▾", color = Color.White.copy(alpha = a), fontSize = s(13f), fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(d(6f)))
                Box(Modifier.size(d(7f)).clip(CircleShape).background(SubwayPalette.Green.copy(alpha = a)))
                Spacer(Modifier.width(d(5f)))
                Text("외선순환", color = Color(0xFFCBD5E1).copy(alpha = a), fontSize = s(13f))
                Spacer(Modifier.width(d(10f)))
                for (g in listOf("⇄", "—", "✕")) {
                    Box(
                        Modifier.padding(start = d(5f)).size(d(28f)).clip(CircleShape).background(Color.White.copy(alpha = 0.08f * a)),
                        contentAlignment = Alignment.Center,
                    ) { Text(g, color = Color(0xFFCBD5E1).copy(alpha = a), fontSize = s(13f), fontWeight = FontWeight.Bold) }
                }
            }
            Spacer(Modifier.height(d(9f)))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("교대", color = Color(0xFF7C8798).copy(alpha = a), fontSize = s(13f))
                Text(" › ", color = Color(0xFF475569).copy(alpha = a), fontSize = s(15f))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(d(10f)))
                        .background(green.copy(alpha = 0.22f * a))
                        .border(1.5.dp, green.copy(alpha = a), RoundedCornerShape(d(10f)))
                        .padding(horizontal = d(12f), vertical = d(3f))
                ) {
                    Text("강남", color = Color.White.copy(alpha = a), fontSize = s(20f), fontWeight = FontWeight.ExtraBold)
                }
                Text(" › ", color = SubwayPalette.Sky.copy(alpha = a), fontSize = s(15f), fontWeight = FontWeight.Bold)
                Text("역삼", color = SubwayPalette.SkyText.copy(alpha = a), fontSize = s(15f), fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(d(8f)))
            Canvas(Modifier.width(d(220f)).height(d(12f))) {
                val y = size.height / 2
                val w = 4.dp.toPx() * scale.coerceAtMost(1.5f)
                drawLine(SubwayPalette.Line.copy(alpha = a), Offset(0f, y), Offset(size.width, y), w, StrokeCap.Round)
                val px = size.width * 0.42f
                drawLine(green.copy(alpha = a), Offset(0f, y), Offset(px, y), w, StrokeCap.Round)
                drawCircle(green.copy(alpha = 0.45f * a), size.height / 2, Offset(px, y))
                drawCircle(Color.White.copy(alpha = a), size.height / 3.2f, Offset(px, y))
            }
            Spacer(Modifier.height(d(7f)))
            Text("🎯 삼성까지 3역 · 6분 · 09:42", color = Color.White.copy(alpha = a), fontSize = s(15f), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun PermissionRow(title: String, desc: String, granted: Boolean, actionLabel: String, onAction: () -> Unit) {
    val color = if (granted) SubwayPalette.Green else SubwayPalette.Amber
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(color.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (granted) "✓" else "!", color = color, fontWeight = FontWeight.Black, fontSize = 17.sp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(desc, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
        }
        if (!granted) {
            Spacer(Modifier.width(8.dp))
            TextButton(
                onClick = onAction,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(SubwayPalette.Blue.copy(alpha = 0.16f)),
            ) { Text(actionLabel, color = SubwayPalette.Blue, style = MaterialTheme.typography.titleSmall) }
        }
    }
}
