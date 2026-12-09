@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.example.subwayminipopup.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.subwayminipopup.data.AppPrefs
import com.example.subwayminipopup.data.ArrivalApi
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationLoader
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.location.SubwayPathFinder
import com.example.subwayminipopup.service.SubwayOverlayService
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.service.LiveStore

/** 노선 항목 이름표: 순환선은 "순환", 응암순환은 그대로, 나머지는 "처음 ↔ 끝" */
private fun branchLabel(repo: StationRepository, line: String): String {
    val list = repo.lineStations(line)
    return when {
        repo.isCircular(line) -> "순환 본선"
        repo.isOneWay(line) -> repo.directionLabel(line, 1)
        list.isEmpty() -> line
        else -> "${list.first().cleanName} ↔ ${list.last().cleanName}"
    }
}

/** 노선 안내 한 줄 (순환·한 방향·미개통 구간) */
private fun lineNote(repo: StationRepository, line: String, family: String): String? = when {
    repo.isCircular(line) -> "순환선이에요. 맨 아래 역 다음은 다시 맨 위 역으로 이어져요."
    repo.isOneWay(line) -> "한 방향으로만 다녀요: 응암 → 역촌 → … → 구산 → 응암 → 새절"
    family == "GTX-A" -> "서울역~수서 구간은 아직 안 이어졌어요. (2027년 예정)"
    else -> null
}

// ───────────────────────── 노선도 화면 ─────────────────────────

@Composable
fun LineMapScreen(
    pad: PaddingValues,
    onPickDestination: (String) -> Unit,
    onOpenArrivals: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val repo = remember { StationLoader.get(ctx) }
    val prefs = remember { AppPrefs(ctx) }
    val destination = remember { prefs.destination }
    val live = LiveStore.state
    val liveStation = live?.currentStation

    val startFamily = remember {
        liveStation?.shortLine
            ?: destination?.let { repo.group(it)?.stations?.firstOrNull()?.shortLine }
            ?: repo.families.first().key
    }
    var family by rememberSaveable { mutableStateOf(startFamily) }
    val lines = remember(family) { repo.stations.filter { it.shortLine == family }.map { it.line }.distinct() }
    var lineIdx by remember(family) {
        mutableIntStateOf(
            liveStation?.takeIf { it.shortLine == family }?.let { s -> lines.indexOf(s.line).coerceAtLeast(0) } ?: 0
        )
    }
    val line = lines.getOrElse(lineIdx) { lines.first() }
    val stations = remember(line) { repo.lineStations(line) }
    val color = parseLineColor(stations.firstOrNull()?.colorHex)
    var picked by remember { mutableStateOf<Station?>(null) }

    // 전체 지도에 그릴 경로: 운행 중이면 그 경로, 아니면 지금 위치 근처 역 → 목적지
    val dest = live?.destinationName ?: destination
    var myPos by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    LaunchedEffect(dest) {
        if (liveStation == null && dest != null && SubwayOverlayService.hasLocationPermission(ctx)) {
            fetchLocation(ctx) { lat, lng -> myPos = lat to lng }
        }
    }
    val fallbackPlan: RoutePlan? = remember(myPos, dest) {
        val o = myPos?.let { (lat, lng) -> repo.nearest(lat, lng, null, 1).firstOrNull()?.first }
        if (o != null && dest != null) SubwayPathFinder(repo).plan(o, dest, prefs.routeMode) else null
    }
    val plan: RoutePlan? = live?.route ?: fallbackPlan

    // 보기: 0 전체 지도, 1 호선별 목록
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val header: @Composable () -> Unit = {
        // 제목 옆에 보기 바꾸기 단추 하나 (지도 칸을 넓게)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "노선도",
                style = MaterialTheme.typography.headlineSmall,
                color = SubwayPalette.Text,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (mode == 0) "📋 호선별 목록" else "🗺️ 전체 지도",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = SubwayPalette.SkyText,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(SubwayPalette.CardHigh)
                    .clickable { mode = if (mode == 0) 1 else 0 }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
        if (mode == 1) {
            Text(
                "호선을 고르고, 역을 누르면 목적지·실시간 도착을 볼 수 있어요",
                style = MaterialTheme.typography.bodyMedium,
                color = SubwayPalette.SubText,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }

    val listState = rememberLazyListState()
    val headerCount = 3
    val focusIndex = stations.indexOfFirst { s ->
        liveStation != null && s.cleanName == liveStation.cleanName
    }.takeIf { it >= 0 } ?: stations.indexOfFirst { it.cleanName == destination }
    LaunchedEffect(line) {
        if (focusIndex >= 0) listState.scrollToItem((headerCount + focusIndex - 2).coerceAtLeast(0))
        else listState.scrollToItem(0)
    }

    if (mode == 0) {
        NetworkMapView(repo, pad, liveStation, dest, plan, header) { picked = it }
    } else LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = pad.calculateTopPadding() + 12.dp,
            bottom = pad.calculateBottomPadding() + 24.dp,
        ),
    ) {
        item { Column { header() } }

        // ── 호선 고르기
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
            ) {
                items(repo.families) { f ->
                    val on = f.key == family
                    val c = parseLineColor(f.colorHex)
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (on) c.copy(alpha = 0.25f) else SubwayPalette.CardHigh)
                            .border(1.5.dp, if (on) c else Color.Transparent, RoundedCornerShape(50))
                            .clickable { family = f.key }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LineBadge(f.key, f.colorHex, 24.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            f.label,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }
        }

        // ── 갈래 고르기 + 안내
        item {
            Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (lines.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        lines.forEachIndexed { i, l ->
                            val on = i == lineIdx
                            Text(
                                branchLabel(repo, l),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                                color = if (on) Color.White else SubwayPalette.SubText,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (on) color else SubwayPalette.CardHigh)
                                    .clickable { lineIdx = i }
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                            )
                        }
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(SubwayPalette.Card)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (stations.isNotEmpty()) "${branchLabel(repo, line)} · ${stations.size}역" else line,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        lineNote(repo, line, family)?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.SubText)
                        }
                        if (!ArrivalApi.isCovered(family)) {
                            Text("이 노선은 실시간 도착 정보가 없어요.", style = MaterialTheme.typography.bodyMedium, color = SubwayPalette.Muted)
                        }
                    }
                }
            }
        }

        // ── 역 목록 (노선 색 선 + 점)
        itemsIndexed(stations, key = { _, s -> s.id }) { i, s ->
            StationMapRow(
                repo = repo,
                station = s,
                color = color,
                first = i == 0,
                last = i == stations.lastIndex,
                circular = repo.isCircular(line),
                isCurrent = liveStation != null && s.cleanName == liveStation.cleanName,
                isDestination = s.cleanName == destination,
                onClick = { picked = s },
            )
        }
    }

    picked?.let { s ->
        StationActionDialog(
            repo = repo,
            station = s,
            onDismiss = { picked = null },
            onDestination = { picked = null; onPickDestination(s.cleanName) },
            onArrivals = { picked = null; onOpenArrivals(s.cleanName) },
            onSaveCommute = { home ->
                val p = AppPrefs(ctx)
                if (home) p.homeStation = s.cleanName else p.workStation = s.cleanName
                picked = null
                android.widget.Toast.makeText(ctx, (if (home) "🏠 집" else "🏢 회사") + "역을 ${s.cleanName}(으)로 정했어요", android.widget.Toast.LENGTH_SHORT).show()
            },
        )
    }
}

@Composable
private fun StationMapRow(
    repo: StationRepository,
    station: Station,
    color: Color,
    first: Boolean,
    last: Boolean,
    circular: Boolean,
    isCurrent: Boolean,
    isDestination: Boolean,
    onClick: () -> Unit,
) {
    val transfers = remember(station.id) { repo.transferFamilies(station) }
    val card = SubwayPalette.Card
    val isTransfer = transfers.isNotEmpty()
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (isCurrent) color.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(44.dp)
                .fillMaxHeight()
                .drawBehind {
                    val cx = size.width / 2
                    val cy = size.height / 2
                    val w = 6.dp.toPx()
                    if (!first || circular) drawLine(color, Offset(cx, 0f), Offset(cx, cy), w)
                    if (!last || circular) drawLine(color, Offset(cx, cy), Offset(cx, size.height), w)
                    when {
                        isCurrent -> {
                            drawCircle(color.copy(alpha = 0.25f), 17.dp.toPx(), Offset(cx, cy))
                            drawCircle(Color.White, 11.dp.toPx(), Offset(cx, cy))
                            drawCircle(color, 8.5.dp.toPx(), Offset(cx, cy), style = Stroke(5.dp.toPx()))
                        }
                        isTransfer -> {
                            drawCircle(Color.White, 10.dp.toPx(), Offset(cx, cy))
                            drawCircle(SubwayPalette.Navy, 8.dp.toPx(), Offset(cx, cy), style = Stroke(2.5.dp.toPx()))
                        }
                        else -> {
                            drawCircle(card, 8.dp.toPx(), Offset(cx, cy))
                            drawCircle(color, 6.dp.toPx(), Offset(cx, cy), style = Stroke(4.dp.toPx()))
                        }
                    }
                }
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    station.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = if (isCurrent || isDestination || isTransfer) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = SubwayPalette.Text,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isCurrent) { Spacer(Modifier.width(8.dp)); MapPill("지금", SubwayPalette.Green) }
                if (isDestination) { Spacer(Modifier.width(8.dp)); MapPill("목적지", SubwayPalette.Amber) }
            }
            if (isTransfer) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    transfers.forEach { f -> LineBadge(f, repo.familyColor(f), 22.dp) }
                }
            }
        }
        Text("›", style = MaterialTheme.typography.titleLarge, color = SubwayPalette.Muted, modifier = Modifier.padding(end = 12.dp))
    }
}

@Composable
private fun MapPill(text: String, color: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    )
}

/** 역을 눌렀을 때: 목적지로 / 실시간 도착 */
@Composable
private fun StationActionDialog(
    repo: StationRepository,
    station: Station,
    onDismiss: () -> Unit,
    onDestination: () -> Unit,
    onArrivals: () -> Unit,
    onSaveCommute: (home: Boolean) -> Unit,
) {
    val group = remember(station.id) { repo.group(station.cleanName) }
    val families = group?.stations?.map { it.shortLine }?.distinct().orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SubwayPalette.Card,
        title = { Text(station.name, style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (families.size > 1) {
                    Text("🔁 여기서 갈아탈 수 있는 노선 ${families.size}개", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    families.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LineBadge(f, repo.familyColor(f), 26.dp)
                            Spacer(Modifier.width(4.dp))
                            Text(StationRepository.familyLabel(f), style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                }
                DialogButton("🎯  목적지로 정하기", SubwayPalette.Blue, Color.White, onDestination)
                if (families.any { ArrivalApi.isCovered(it) }) {
                    DialogButton("⏱  실시간 도착 보기", SubwayPalette.CardHigh, SubwayPalette.Text, onArrivals)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { DialogButton("🏠 집으로 저장", SubwayPalette.CardHigh, SubwayPalette.Text) { onSaveCommute(true) } }
                    Box(Modifier.weight(1f)) { DialogButton("🏢 회사로 저장", SubwayPalette.CardHigh, SubwayPalette.Text) { onSaveCommute(false) } }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기", color = SubwayPalette.SubText) } },
    )
}

@Composable
private fun DialogButton(label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        FitText(label, MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = fg, minScale = 0.7f)
    }
}
