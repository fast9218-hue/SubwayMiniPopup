@file:OptIn(ExperimentalLayoutApi::class)

package com.example.subwayminipopup.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationRepository
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// ───────────────────────── 지도 자료 ─────────────────────────

/** 지도 위 역 하나. 이름이 같고 1km 안에 있는 역들은 하나로 묶음 (= 환승역) */
internal class MapStop(
    val name: String,
    val x: Float,
    val y: Float,
    val families: List<String>,
    val stations: List<Station>,
) {
    val isTransfer: Boolean get() = families.size > 1
}

/** 노선 항목 하나의 선 (좌표는 미터 단위, 서울시청 근처가 0,0) */
internal class MapLine(val family: String, val color: Color, val xs: FloatArray, val ys: FloatArray, val closed: Boolean)

internal class NetworkModel(repo: StationRepository) {
    val lines: List<MapLine>
    val stops: List<MapStop>
    private val stopById = HashMap<String, MapStop>()

    init {
        val ls = ArrayList<MapLine>()
        for (line in repo.stations.map { it.line }.distinct()) {
            val list = repo.lineStations(line)
            if (list.size < 2) continue
            ls += MapLine(
                list.first().shortLine, parseLineColor(list.first().colorHex),
                FloatArray(list.size) { wx(list[it].lng) }, FloatArray(list.size) { wy(list[it].lat) },
                repo.isCircular(line),
            )
        }
        // 같은 열차로 이어지는 곳 (6호선 응암순환)
        for ((a, b) in repo.continuations) {
            ls += MapLine(a.shortLine, parseLineColor(a.colorHex), floatArrayOf(wx(a.lng), wx(b.lng)), floatArrayOf(wy(a.lat), wy(b.lat)), false)
        }
        lines = ls

        val st = ArrayList<MapStop>()
        for ((name, group) in repo.stations.groupBy { it.cleanName }) {
            val clusters = ArrayList<MutableList<Station>>()
            for (s in group) {
                val c = clusters.firstOrNull { StationRepository.isTransferDistance(it.first(), s) }
                if (c != null) c += s else clusters += mutableListOf(s)
            }
            for (c in clusters) {
                val fam = c.map { it.shortLine }.distinct().sortedBy { StationRepository.familyRank(it) }
                val stop = MapStop(
                    name, c.map { wx(it.lng) }.average().toFloat(), c.map { wy(it.lat) }.average().toFloat(), fam, c,
                )
                st += stop
                c.forEach { stopById[it.id] = stop }
            }
        }
        stops = st
    }

    fun stopOf(s: Station): MapStop? = stopById[s.id]

    companion object {
        private const val LAT0 = 37.5665
        private const val LNG0 = 126.978
        private val MX = 111_320.0 * cos(Math.toRadians(LAT0))
        private const val MY = 110_540.0
        fun wx(lng: Double) = ((lng - LNG0) * MX).toFloat()
        fun wy(lat: Double) = (-(lat - LAT0) * MY).toFloat()
    }
}

// ───────────────────────── 전체 노선도 ─────────────────────────

/**
 * 수도권 전체 노선도 (실제 위치 기준).
 * - 두 손가락으로 확대·이동, 두 번 누르면 확대, 역을 누르면 자세히
 * - 흰 동그라미 = 갈아타는 역
 * - 목적지가 있으면 경로를 굵게, 환승역에 '환승' 표시
 * - 위쪽 노선 칩을 누르면 그 노선만 또렷하게 (어디서 갈아타는지 보기 좋게)
 */
@Composable
fun NetworkMapView(
    repo: StationRepository,
    pad: PaddingValues,
    liveStation: Station?,
    destination: String?,
    plan: RoutePlan?,
    header: @Composable () -> Unit,
    onPick: (Station) -> Unit,
) {
    val model = remember(repo) { NetworkModel(repo) }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 800)
    var size by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(0f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var highlight by rememberSaveable { mutableStateOf<String?>(null) }
    // 위(제목·칩) / 아래(경로 카드)에 가려지는 높이 → 지도 가운데를 그 사이로
    var topH by remember { mutableIntStateOf(0) }
    var botH by remember { mutableIntStateOf(0) }
    val padBottomPx = with(density) { pad.calculateBottomPadding().toPx() + 10.dp.toPx() }
    val sidePx = with(density) { 12.dp.toPx() }
    val buttonsPx = with(density) { 76.dp.toPx() }

    val routeStops: List<Pair<MapStop, Int>> = remember(plan) {
        // (역, 종류) 종류: 0 출발, 1 환승, 2 도착
        val out = ArrayList<Pair<MapStop, Int>>()
        if (plan != null && !plan.isArrived) {
            model.stopOf(plan.origin)?.let { out += it to 0 }
            plan.segments.dropLast(1).forEach { seg -> model.stopOf(seg.to)?.let { out += it to 1 } }
            plan.destination?.let { d -> model.stopOf(d)?.let { out += it to 2 } }
        }
        out
    }
    val liveStop = liveStation?.let { model.stopOf(it) }
    val destStop = destination?.let { d -> model.stops.firstOrNull { it.name == d } }

    // 화면 크기에 맞춘 확대 한계 (제스처 안에서도 늘 지금 크기로 계산)
    fun minScale() = if (size.width > 0) size.width / 160_000f else 0.001f
    fun maxScale() = if (size.width > 0) size.width / 1_200f else 1f
    val routeAll: Set<MapStop> = remember(plan) {
        plan?.segments?.flatMap { seg -> seg.stations.mapNotNull { model.stopOf(it) } }?.toHashSet() ?: emptySet()
    }

    fun viewTop() = topH.toFloat()
    fun viewBottom() = (size.height - botH - padBottomPx).coerceAtLeast(viewTop() + 100f)
    fun viewCenter() = Offset((sidePx + size.width - buttonsPx) / 2f, (viewTop() + viewBottom()) / 2f)

    fun centerOn(x: Float, y: Float) {
        val c = viewCenter()
        offset = Offset(c.x - x * scale, c.y - y * scale)
    }

    fun fit(xs: List<Float>, ys: List<Float>) {
        if (xs.isEmpty() || size.width == 0) return
        val w = (xs.max() - xs.min()).coerceAtLeast(3_000f)
        val h = (ys.max() - ys.min()).coerceAtLeast(3_000f)
        val aw = size.width - sidePx - buttonsPx
        val ah = viewBottom() - viewTop()
        scale = min(aw * 0.86f / w, ah * 0.86f / h).coerceIn(minScale(), maxScale())
        centerOn((xs.max() + xs.min()) / 2, (ys.max() + ys.min()) / 2)
    }

    fun fitRoute() {
        val p = plan ?: return
        val pts = p.segments.flatMap { it.stations }.mapNotNull { model.stopOf(it) }
        fit(pts.map { it.x }, pts.map { it.y })
    }

    fun zoomAt(p: Offset, z: Float) {
        val ns = (scale * z).coerceIn(minScale(), maxScale())
        val k = ns / scale
        offset = p - (p - offset) * k
        scale = ns
    }

    // 처음 열 때: 경로가 있으면 경로 전체, 아니면 지금 역(또는 목적지, 서울 시내) 근처
    LaunchedEffect(size, plan, topH, botH) {
        if (size.width == 0 || topH == 0 || botH == 0) return@LaunchedEffect
        if (scale == 0f) {
            scale = size.width / 24_000f
            val focus = liveStop ?: destStop
            if (plan != null && !plan.isArrived) fitRoute() else centerOn(focus?.x ?: 0f, focus?.y ?: 0f)
        }
    }

    val textColor = SubwayPalette.Text
    val cardColor = SubwayPalette.Card
    val outline = Color(0xFF0B1220)
    val green = SubwayPalette.Green
    val amber = SubwayPalette.Amber
    val transferStyle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = textColor)
    val stopStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = textColor)
    val badgeStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)

    Box(Modifier.fillMaxSize()) {
        Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged { size = it }
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        if (scale > 0f) {
                            zoomAt(centroid, zoom)
                            offset += pan
                        }
                    }
                }
                .pointerInput(model, highlight, liveStop, destStop, routeStops, onPick) {
                    detectTapGestures(
                        onDoubleTap = { p -> if (scale > 0f) zoomAt(p, 2f) },
                        onTap = { p ->
                            if (scale <= 0f) return@detectTapGestures
                            val touch = 30.dp.toPx()
                            var best: MapStop? = null
                            var bestD = Float.MAX_VALUE
                            val detail = 1000f * scale / density.density >= DETAIL_KM_DP
                            for (s in model.stops) {
                                if (!s.isTransfer && !detail && s !== liveStop && s !== destStop &&
                                    routeStops.none { it.first === s } && highlight?.let { it in s.families } != true
                                ) continue
                                val d = hypot(s.x * scale + offset.x - p.x, s.y * scale + offset.y - p.y)
                                // 환승역을 조금 더 잘 잡히게
                                val dd = if (s.isTransfer) d * 0.85f else d
                                if (dd < bestD) { bestD = dd; best = s }
                            }
                            if (best != null && bestD <= touch) onPick(best.stations.first())
                        },
                    )
                },
        ) {
            if (scale <= 0f) return@Canvas
            val kmDp = 1000f * scale / density.density
            val lineW = (scale * 130f).coerceIn(3.dp.toPx(), 9.dp.toPx())
            val routeOn = plan != null && !plan.isArrived && highlight == null

            fun sx(x: Float) = x * scale + offset.x
            fun sy(y: Float) = y * scale + offset.y

            // 1) 노선 선
            for (l in model.lines) {
                val a = when {
                    highlight != null -> if (l.family == highlight) 1f else 0.14f
                    routeOn -> 0.28f
                    else -> 1f
                }
                drawPolyline(l.xs, l.ys, l.closed, ::sx, ::sy, l.color.copy(alpha = a), lineW)
            }
            // 2) 경로 (굵게)
            if (routeOn) {
                for (seg in plan!!.segments) {
                    val pts = seg.stations.mapNotNull { model.stopOf(it) }
                    if (pts.size < 2) continue
                    val c = parseLineColor(seg.colorHex)
                    drawPolyline(
                        FloatArray(pts.size) { pts[it].x }, FloatArray(pts.size) { pts[it].y }, false, ::sx, ::sy,
                        Color.White.copy(alpha = if (SubwayPalette.light) 0f else 0.9f), lineW * 2.3f,
                    )
                    drawPolyline(FloatArray(pts.size) { pts[it].x }, FloatArray(pts.size) { pts[it].y }, false, ::sx, ::sy, c, lineW * 1.7f)
                }
            }

            // 3) 역 표시
            val margin = 40.dp.toPx()
            val vis = Rect(-margin, -margin, size.width + margin, size.height + margin)
            val showDots = kmDp >= DETAIL_KM_DP
            val routeSet = routeStops.map { it.first }.toHashSet()
            for (s in model.stops) {
                val p = Offset(sx(s.x), sy(s.y))
                if (!vis.contains(p)) continue
                val relevant = highlight == null || highlight in s.families
                val dim = when {
                    highlight != null -> !relevant
                    routeOn -> s !in routeAll
                    else -> false
                }
                if (s.isTransfer) {
                    val r = lineW * 0.95f + 2.dp.toPx()
                    drawCircle(Color.White.copy(alpha = if (dim) 0.35f else 1f), r, p)
                    drawCircle(outline.copy(alpha = if (dim) 0.3f else 0.9f), r, p, style = Stroke(1.8.dp.toPx()))
                } else if (showDots || (highlight != null && relevant && kmDp >= MID_KM_DP)) {
                    val c = parseLineColor(s.stations.first().colorHex)
                    drawCircle(cardColor.copy(alpha = if (dim) 0.4f else 1f), lineW * 0.55f + 1.dp.toPx(), p)
                    drawCircle(c.copy(alpha = if (dim) 0.3f else 1f), lineW * 0.55f + 1.dp.toPx(), p, style = Stroke(2.dp.toPx()))
                }
            }
            // 지금 역 · 목적지 고리
            liveStop?.let { drawCircle(green, lineW + 6.dp.toPx(), Offset(sx(it.x), sy(it.y)), style = Stroke(3.5.dp.toPx())) }
            destStop?.let { drawCircle(amber, lineW + 6.dp.toPx(), Offset(sx(it.x), sy(it.y)), style = Stroke(3.5.dp.toPx())) }

            // 4) 역 이름 (겹치지 않게, 중요한 것부터)
            // 위·아래 카드와 오른쪽 단추 밑에는 이름을 두지 않음 (가려져서 안 보이니까)
            val btnH = (52 * 3 + 10 * 2).dp.toPx()
            val placed = arrayListOf(
                Rect(0f, 0f, size.width.toFloat(), topH * 0.8f),
                Rect(size.width - buttonsPx + 4.dp.toPx(), size.height / 2f - btnH / 2, size.width.toFloat(), size.height / 2f + btnH / 2),
                Rect(0f, size.height - botH - padBottomPx, size.width.toFloat(), size.height.toFloat()),
            )
            val padH = 5.dp.toPx()
            val padV = 2.dp.toPx()
            fun tryPlace(stop: MapStop, layout: TextLayoutResult, bg: Color, gap: Float, alpha: Float = 1f): Boolean {
                val px = sx(stop.x)
                val py = sy(stop.y)
                val w = layout.size.width + padH * 2
                val h = layout.size.height + padV * 2
                val cands = listOf(
                    Offset(px + gap, py - h / 2), Offset(px - gap - w, py - h / 2),
                    Offset(px - w / 2, py - gap - h), Offset(px - w / 2, py + gap),
                )
                for (c in cands) {
                    val r = Rect(c, Size(w, h))
                    if (r.right < 0 || r.left > size.width || r.bottom < 0 || r.top > size.height) continue
                    if (placed.any { it.overlaps(r) }) continue
                    placed += r
                    drawRoundRect(bg, r.topLeft, r.size, CornerRadius(h / 2, h / 2), alpha = alpha)
                    drawText(layout, topLeft = Offset(r.left + padH, r.top + padV), alpha = alpha)
                    return true
                }
                return false
            }
            val gap = lineW + 7.dp.toPx()
            // 먼저: 지금 역 · 목적지 · 경로의 출발/환승/도착
            liveStop?.let { s -> if (vis.contains(Offset(sx(s.x), sy(s.y)))) tryPlace(s, measurer.measure("지금 ${s.name}", badgeStyle), green.copy(alpha = 0.95f), gap) }
            if (routeOn) {
                for ((s, kind) in routeStops) {
                    if (s === liveStop) continue
                    if (!vis.contains(Offset(sx(s.x), sy(s.y)))) continue
                    val (label, bg) = when (kind) {
                        0 -> "출발 ${s.name}" to green.copy(alpha = 0.95f)
                        1 -> "환승 ${s.name}" to SubwayPalette.Blue.copy(alpha = 0.95f)
                        else -> "🎯 ${s.name}" to amber.copy(alpha = 0.95f)
                    }
                    tryPlace(s, measurer.measure(label, badgeStyle), bg, gap)
                }
            } else {
                destStop?.let { s -> if (s !== liveStop && vis.contains(Offset(sx(s.x), sy(s.y)))) tryPlace(s, measurer.measure("🎯 ${s.name}", badgeStyle), amber.copy(alpha = 0.95f), gap) }
            }
            val labelBg = cardColor.copy(alpha = 0.88f)
            // 다음: 갈아타는 역 (노선 많은 역부터)
            if (kmDp >= FAR_KM_DP) {
                val trans = model.stops.filter { it.isTransfer && it !== liveStop && it !== destStop && it !in routeSet }
                    .filter { highlight == null || highlight in it.families }
                    .filter { kmDp >= MID_KM_DP || it.families.size >= 3 || highlight != null }
                    .sortedByDescending { it.families.size }
                for (s in trans) {
                    if (!vis.contains(Offset(sx(s.x), sy(s.y)))) continue
                    tryPlace(s, measurer.measure(s.name, transferStyle), labelBg, gap, if (routeOn && s !in routeAll) 0.6f else 1f)
                }
            }
            // 마지막: 나머지 역 (가까이 확대했을 때, 또는 고른 노선)
            if (showDots || (highlight != null && kmDp >= MID_KM_DP)) {
                for (s in model.stops) {
                    if (s.isTransfer || s === liveStop || s === destStop || s in routeSet) continue
                    if (highlight != null && highlight !in s.families && !showDots) continue
                    if (!vis.contains(Offset(sx(s.x), sy(s.y)))) continue
                    tryPlace(s, measurer.measure(s.name, stopStyle), labelBg, lineW * 0.55f + 5.dp.toPx(), if (routeOn && s !in routeAll) 0.6f else 1f)
                }
            }
        }

        // ── 위: 제목 · 보기 바꾸기 · 노선 칩
        Column(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { topH = it.height }
                .background(Brush.verticalGradient(listOf(SubwayPalette.Navy, SubwayPalette.Navy.copy(alpha = 0.92f), Color.Transparent)))
                .padding(top = pad.calculateTopPadding() + 8.dp, bottom = 16.dp),
        ) {
            Column(Modifier.padding(horizontal = 16.dp)) { header() }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                item {
                    MapChip("전체", null, highlight == null) { highlight = null }
                }
                items(repo.families) { f ->
                    MapChip(f.key, f.colorHex, highlight == f.key) {
                        highlight = if (highlight == f.key) null else f.key
                        // 고른 노선 전체가 보이게
                        if (highlight != null) {
                            val pts = model.stops.filter { f.key in it.families }
                            fit(pts.map { it.x }, pts.map { it.y })
                        }
                    }
                }
            }
        }

        // ── 오른쪽: 확대 · 축소 · 내 위치
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MapButton("+") { zoomAt(viewCenter(), 1.7f) }
            MapButton("−") { zoomAt(viewCenter(), 1 / 1.7f) }
            MapButton("📍") {
                val f = liveStop ?: destStop
                if (f != null) {
                    scale = max(scale, size.width / 12_000f).coerceIn(minScale(), maxScale())
                    centerOn(f.x, f.y)
                } else {
                    scale = (size.width / 24_000f).coerceIn(minScale(), maxScale())
                    centerOn(0f, 0f)
                }
            }
        }

        // ── 아래: 경로 · 환승 요약 (없으면 보는 법)
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = pad.calculateBottomPadding() + 10.dp)
                .onSizeChanged { botH = it.height }
                .clip(RoundedCornerShape(22.dp))
                .background(SubwayPalette.Card.copy(alpha = 0.96f))
                .border(1.dp, SubwayPalette.Hairline, RoundedCornerShape(22.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val p = plan
            if (p != null && !p.isArrived && highlight == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "🎯 ${p.destination?.cleanName ?: destination}까지 · 약 ${p.totalMinutes}분 · " +
                            if (p.transfers == 0) "환승 없음" else "환승 ${p.transfers}번",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "⤢ 경로 전체",
                        style = MaterialTheme.typography.titleSmall,
                        color = SubwayPalette.SkyText,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { fitRoute() }.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    p.segments.forEachIndexed { i, seg ->
                        if (i > 0) Text("→", style = MaterialTheme.typography.titleMedium, color = SubwayPalette.SubText, modifier = Modifier.align(Alignment.CenterVertically))
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(SubwayPalette.CardHigh)
                                .clickable {
                                    model.stopOf(seg.from)?.let { s ->
                                        scale = max(scale, size.width / 10_000f).coerceIn(minScale(), maxScale())
                                        centerOn(s.x, s.y)
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LineBadge(seg.shortLine, seg.colorHex, 24.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                (if (i == 0 && !p.startsWithTransfer) "" else "환승 ") + "${seg.from.cleanName}→${seg.to.cleanName}",
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                    }
                }
            } else if (highlight != null) {
                val f = highlight!!
                val transfers = model.stops.filter { it.isTransfer && f in it.families }
                Text(
                    "${StationRepository.familyLabel(f)} · 갈아타는 역 ${transfers.size}곳",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "흰 동그라미가 갈아타는 역이에요. 역을 누르면 갈아탈 노선을 볼 수 있어요.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SubwayPalette.SubText,
                )
            } else {
                Text("⚪ 흰 동그라미 = 갈아타는 역", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    if (destination == null) "두 손가락으로 벌리면 커져요. 목적지를 정하면 경로와 환승역을 지도에 보여드려요."
                    else "두 손가락으로 벌리면 커져요. 역을 누르면 목적지·도착 정보를 볼 수 있어요.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = SubwayPalette.SubText,
                )
            }
        }
    }
}

/** 확대 정도 기준: 1km가 화면에서 몇 dp인지 */
private const val FAR_KM_DP = 6f
private const val MID_KM_DP = 22f
private const val DETAIL_KM_DP = 60f

private fun DrawScope.drawPolyline(
    xs: FloatArray, ys: FloatArray, closed: Boolean,
    sx: (Float) -> Float, sy: (Float) -> Float, color: Color, width: Float,
) {
    if (color.alpha <= 0f || xs.size < 2) return
    val path = Path()
    path.moveTo(sx(xs[0]), sy(ys[0]))
    for (i in 1 until xs.size) path.lineTo(sx(xs[i]), sy(ys[i]))
    if (closed) path.close()
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
private fun MapChip(label: String, colorHex: String?, on: Boolean, onClick: () -> Unit) {
    val c = colorHex?.let { parseLineColor(it) } ?: SubwayPalette.Blue
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (on) c.copy(alpha = 0.28f) else SubwayPalette.Card.copy(alpha = 0.95f))
            .border(1.5.dp, if (on) c else SubwayPalette.Hairline, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (colorHex != null) {
            LineBadge(label, colorHex, 24.dp)
            Spacer(Modifier.width(6.dp))
            Text(StationRepository.familyLabel(label), style = MaterialTheme.typography.titleMedium, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
        } else {
            Text("🗺️ $label", style = MaterialTheme.typography.titleMedium, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
        }
    }
}

@Composable
private fun MapButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(SubwayPalette.Card.copy(alpha = 0.96f))
            .border(1.dp, SubwayPalette.Hairline, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = SubwayPalette.Text)
    }
}
