@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.example.subwayminipopup.ui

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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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

/** 호선 동그라미 배지. 예: 초록 원 안에 "2" */
@Composable
fun LineBadge(family: String, colorHex: String, size: Dp = 26.dp) {
    val label = StationRepository.familyShortLabel(family)
    Box(
        modifier = Modifier
            .heightIn(min = size)
            .widthIn(min = size)
            .clip(RoundedCornerShape(size / 2))
            .background(parseLineColor(colorHex))
            .padding(horizontal = if (label.length > 1) 7.dp else 0.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.5f).sp,
            maxLines = 1,
        )
    }
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = SubwayPalette.Card),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
fun SettingSwitch(title: String, desc: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (desc != null) Text(desc, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

fun alertColor(level: DestinationAlertLevel): Color = when (level) {
    DestinationAlertLevel.APPROACHING, DestinationAlertLevel.APPROACHING_TRANSFER -> SubwayPalette.Amber
    DestinationAlertLevel.AT_TRANSFER -> SubwayPalette.Sky
    DestinationAlertLevel.ARRIVED -> SubwayPalette.Green
    DestinationAlertLevel.PASSED, DestinationAlertLevel.WRONG_DIRECTION -> SubwayPalette.Red
    DestinationAlertLevel.NONE -> SubwayPalette.Text
}

/** 앱 화면의 큰 실시간 전광판 */
@Composable
fun LiveBoard(s: SubwayRouteState) {
    val lineColor = parseLineColor(s.lineColorHex)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (s.shortLine.isNotEmpty()) {
                LineBadge(s.shortLine, s.lineColorHex, 30.dp)
                Spacer(Modifier.width(8.dp))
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
                s.isEstimated -> Color(0xFFC084FC) to "추정"
                s.isSignalWeak -> SubwayPalette.Amber to "신호 약함"
                s.isOutOfRange -> SubwayPalette.Amber to "역 밖"
                else -> SubwayPalette.Green to "실시간"
            }
            Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = dot)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                s.prevStation?.name ?: "",
                style = MaterialTheme.typography.titleMedium,
                color = SubwayPalette.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(0.8f),
            )
            Text("  ›  ", color = SubwayPalette.Muted, style = MaterialTheme.typography.titleLarge)
            Box(
                Modifier
                    .weight(1.4f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(SubwayPalette.CardHigh)
                    .border(2.dp, lineColor, RoundedCornerShape(14.dp))
                    .padding(vertical = 8.dp, horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    s.currentStation?.name ?: if (s.isOutOfRange) "역 밖" else "탐색 중",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text("  ›  ", color = SubwayPalette.Sky, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                s.nextStation?.name ?: "",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF7DD3FC),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        LinearProgressIndicator(
            progress = { (s.progressPercent / 100f).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
            color = lineColor,
            trackColor = SubwayPalette.Line,
        )
        val dest = s.destinationName
        if (dest != null && s.alertLevel == DestinationAlertLevel.NONE && s.remainingStops != null) {
            Text(
                "🎯 ${dest}까지 ${s.remainingStops}역" +
                    (s.remainingMinutes?.let { " · 약 ${it}분" } ?: "") +
                    (s.etaText?.let { " · $it 도착" } ?: ""),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        } else if (s.statusMessage.isNotEmpty()) {
            Text(
                s.statusMessage,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = alertColor(s.alertLevel),
            )
        }
        if (dest != null && s.nextTransferStation != null && (s.stopsToTransfer ?: 0) > 0) {
            Text(
                "🔁 ${s.stopsToTransfer}역 후 ${s.nextTransferStation}에서 ${s.nextTransferLine ?: ""}" +
                    (s.nextTransferBound?.let { " $it" } ?: "") +
                    (s.fastTransferDoor?.let { " · 빠른환승 $it" } ?: ""),
                style = MaterialTheme.typography.titleMedium,
                color = SubwayPalette.Sky,
            )
        }
    }
}

/** 경로 미리보기: 노선 색 막대로 그린 타임라인 */
@Composable
fun RouteTimeline(plan: RoutePlan, repo: StationRepository) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        plan.segments.forEachIndexed { i, seg ->
            val color = parseLineColor(seg.colorHex)
            val isTransfer = i > 0 || plan.startsWithTransfer
            val door = if (i > 0) {
                val prev = plan.segments[i - 1]
                FastTransferGuide.fastDoor(
                    prev.to.name, prev.shortLine, repo.directionBetween(prev.stations[0], prev.stations[1]), seg.shortLine,
                )
            } else null
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(
                    Modifier
                        .width(8.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(4.dp))
                        .background(color)
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.padding(vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LineBadge(seg.shortLine, seg.colorHex, 24.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            seg.from.name + if (isTransfer) " 환승" else " 승차",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        "${seg.boundLabel} · ${seg.stops}역 · 약 ${(seg.seconds + 59) / 60}분",
                        style = MaterialTheme.typography.bodyLarge,
                        color = SubwayPalette.SubText,
                    )
                    if (door != null) {
                        Text("🚪 빠른환승 $door", style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.Sky)
                    }
                }
            }
        }
        val eta = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(System.currentTimeMillis() + plan.totalSeconds * 1000L))
        Text(
            "🏁 ${plan.destination?.cleanName ?: ""} 도착 · ${plan.totalStops}역 · 환승 ${plan.transfers}회 · 약 ${plan.totalMinutes}분 ($eta)",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** 설정 화면에서 보는 팝업 미리보기 (실제 팝업과 같은 비율로 커짐) */
@Composable
fun PopupPreview(scale: Float, alpha: Int) {
    val a = alpha / 100f
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF2A3550))
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .clip(RoundedCornerShape((18 * scale).dp))
                .background(Color(0xFF101520).copy(alpha = 0.95f * a))
                .border(1.dp, Color.White.copy(alpha = 0.2f * a), RoundedCornerShape((18 * scale).dp))
                .padding(horizontal = (12 * scale).dp, vertical = (9 * scale).dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF00A84D).copy(alpha = a))
                        .padding(horizontal = (8 * scale).dp, vertical = (2 * scale).dp)
                ) {
                    Text("2호선 ▾", color = Color.White.copy(alpha = a), fontSize = (13 * scale).sp, fontWeight = FontWeight.Bold)
                }
                Text(" ● ", color = SubwayPalette.Green.copy(alpha = a), fontSize = (11 * scale).sp)
                Text("외선순환", color = Color(0xFFCBD5E1).copy(alpha = a), fontSize = (13 * scale).sp)
            }
            Spacer(Modifier.height((7 * scale).dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("교대", color = SubwayPalette.Muted.copy(alpha = a), fontSize = (13 * scale).sp)
                Text(" › ", color = Color(0xFF475569).copy(alpha = a), fontSize = (16 * scale).sp)
                Box(
                    Modifier
                        .clip(RoundedCornerShape((8 * scale).dp))
                        .background(Color(0xFF243044).copy(alpha = a))
                        .padding(horizontal = (8 * scale).dp, vertical = (3 * scale).dp)
                ) {
                    Text("강남", color = Color.White.copy(alpha = a), fontSize = (20 * scale).sp, fontWeight = FontWeight.Bold)
                }
                Text(" › ", color = SubwayPalette.Sky.copy(alpha = a), fontSize = (16 * scale).sp)
                Text("역삼", color = Color(0xFF7DD3FC).copy(alpha = a), fontSize = (15 * scale).sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height((5 * scale).dp))
            Text("🎯 삼성까지 3역 · 6분", color = Color.White.copy(alpha = a), fontSize = (15 * scale).sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun PermissionRow(title: String, desc: String, granted: Boolean, actionLabel: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (granted) "✅" else "⚠️", fontSize = 22.sp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(desc, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
        }
        if (!granted) {
            Spacer(Modifier.width(8.dp))
            androidx.compose.material3.FilledTonalButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}
