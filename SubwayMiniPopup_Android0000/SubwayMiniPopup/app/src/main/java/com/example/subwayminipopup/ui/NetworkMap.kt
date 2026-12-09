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
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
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
    val families: List<String>,
    val stations: List<Station>,
    raw: List<Pair<Float, Float>>,
) {
    val isTransfer: Boolean get() = families.size > 1
    val x: Float = raw.map { it.first }.average().toFloat()
    val y: Float = raw.map { it.second }.average().toFloat()

    /** 노선별 역 자리 (겹치는 점은 하나로, 가까운 순으로 이어짐) — 선 위에 정확히 그리기용 */
    val pxs: FloatArray
    val pys: FloatArray

    init {
        val pts = ArrayList<Pair<Float, Float>>()
        for (p in raw) {
            if (pts.none { hypot(it.first - p.first, it.second - p.second) < 15f }) pts += p
        }
        // 가까운 점끼리 차례로 (알약이 꼬이지 않게)
        val ordered = ArrayList<Pair<Float, Float>>()
        if (pts.isNotEmpty()) {
            val rest = pts.toMutableList()
            var cur = rest.minByOrNull { it.first }!!
            rest.remove(cur)
            ordered += cur
            while (rest.isNotEmpty()) {
                val c = cur
                cur = rest.minByOrNull { hypot(it.first - c.first, it.second - c.second) }!!
                rest.remove(cur)
                ordered += cur
            }
        }
        pxs = FloatArray(ordered.size) { ordered[it].first }
        pys = FloatArray(ordered.size) { ordered[it].second }
    }
}

/**
 * 반듯한 노선도 자리 (assets/schematic.json).
 * 실제 역 위치를 바탕으로 선이 가로·세로·45도로만 가도록 새로 배치한 것. 1000 = 한 칸.
 */
internal class SchematicLayout(
    private val pos: Map<String, Pair<Float, Float>>,
    val riverXs: FloatArray,
    val riverYs: FloatArray,
) {
    fun of(s: Station): Pair<Float, Float>? = pos[s.id]

    companion object {
        @Volatile private var cached: SchematicLayout? = null

        fun get(ctx: android.content.Context): SchematicLayout? {
            cached?.let { return it }
            return try {
                val text = ctx.assets.open("schematic.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
                parse(text).also { cached = it }
            } catch (e: Exception) {
                null
            }
        }

        fun parse(text: String): SchematicLayout {
            val o = org.json.JSONObject(text)
            val p = o.getJSONObject("pos")
            val map = HashMap<String, Pair<Float, Float>>()
            for (k in p.keys()) {
                val a = p.getJSONArray(k)
                map[k] = a.getDouble(0).toFloat() to a.getDouble(1).toFloat()
            }
            val r = o.getJSONArray("river")
            return SchematicLayout(
                map,
                FloatArray(r.length()) { r.getJSONArray(it).getDouble(0).toFloat() },
                FloatArray(r.length()) { r.getJSONArray(it).getDouble(1).toFloat() },
            )
        }
    }
}

/**
 * 노선 항목 하나의 선. [slots]는 구간마다 옆으로 비켜 그릴 칸 수
 * (두 노선이 같은 구간을 같이 달리면 -0.5 / +0.5 처럼 나란히). 실제 위치 지도에서는 없음.
 */
internal class MapLine(
    val family: String, val color: Color, val xs: FloatArray, val ys: FloatArray, val closed: Boolean,
    var slots: FloatArray? = null,
)

internal class NetworkModel(repo: StationRepository, private val schem: SchematicLayout? = null) {
    /** 반듯한 노선도인지 (아니면 실제 위치 지도) */
    val schematic: Boolean = schem != null
    val lines: List<MapLine>
    val stops: List<MapStop>
    private val stopById = HashMap<String, MapStop>()

    private fun px(s: Station): Float = schem?.of(s)?.first ?: wx(s.lng)
    private fun py(s: Station): Float = schem?.of(s)?.second ?: wy(s.lat)

    private fun makeLine(family: String, color: Color, list: List<Station>, closed: Boolean): MapLine? {
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        for (st in list) {
            val x = px(st)
            val y = py(st)
            // 같은 자리가 이어지면 하나로 (반듯한 노선도에서 한 역에 묶인 경우)
            if (xs.isNotEmpty() && hypot(xs.last() - x, ys.last() - y) < 1f) continue
            xs += x
            ys += y
        }
        if (closed && xs.size > 2 && hypot(xs.first() - xs.last(), ys.first() - ys.last()) < 1f) {
            xs.removeAt(xs.size - 1); ys.removeAt(ys.size - 1)
        }
        if (xs.size < 2) return null
        return MapLine(family, color, xs.toFloatArray(), ys.toFloatArray(), closed && xs.size > 2)
    }

    init {
        val ls = ArrayList<MapLine>()
        for (line in repo.stations.map { it.line }.distinct()) {
            val list = repo.lineStations(line)
            if (list.size < 2) continue
            makeLine(list.first().shortLine, parseLineColor(list.first().colorHex), list, repo.isCircular(line))?.let { ls += it }
        }
        // 같은 열차로 이어지는 곳 (6호선 응암순환)
        for ((a, b) in repo.continuations) {
            makeLine(a.shortLine, parseLineColor(a.colorHex), listOf(a, b), false)?.let { ls += it }
        }
        lines = ls
        if (schem != null) assignSlots(ls)

        val st = ArrayList<MapStop>()
        for ((name, group) in repo.stations.groupBy { it.cleanName }) {
            val clusters = ArrayList<MutableList<Station>>()
            for (s in group) {
                val c = clusters.firstOrNull { StationRepository.isTransferDistance(it.first(), s) }
                if (c != null) c += s else clusters += mutableListOf(s)
            }
            for (c in clusters) {
                val fam = c.map { it.shortLine }.distinct().sortedBy { StationRepository.familyRank(it) }
                val stop = MapStop(name, fam, c, c.map { px(it) to py(it) })
                st += stop
                c.forEach { stopById[it.id] = stop }
            }
        }
        stops = st
    }

    /** 여러 노선이 같은 두 역 사이를 같이 달리면 나란히 비켜 그리도록 칸을 나눔 */
    private fun assignSlots(ls: List<MapLine>) {
        fun key(x: Float, y: Float) = (Math.round(x).toLong() shl 32) xor (Math.round(y).toLong() and 0xffffffffL)
        val famsOf = HashMap<Pair<Long, Long>, MutableSet<String>>()
        fun edges(l: MapLine): List<Pair<Long, Long>> {
            val n = l.xs.size
            val segs = if (l.closed) n else n - 1
            return List(segs) { i ->
                val j = (i + 1) % n
                key(l.xs[i], l.ys[i]) to key(l.xs[j], l.ys[j])
            }
        }
        fun canon(e: Pair<Long, Long>) = if (e.first <= e.second) e else e.second to e.first
        for (l in ls) for (e in edges(l)) famsOf.getOrPut(canon(e)) { HashSet() } += l.family
        for (l in ls) {
            val es = edges(l)
            if (es.none { (famsOf[canon(it)]?.size ?: 1) > 1 }) continue
            l.slots = FloatArray(es.size) { i ->
                val e = es[i]
                val fams = famsOf[canon(e)]!!.sortedBy { StationRepository.familyRank(it) }
                if (fams.size < 2) 0f
                else {
                    val v = fams.indexOf(l.family) - (fams.size - 1) / 2f
                    if (e.first <= e.second) v else -v
                }
            }
        }
    }

    /** 한 화면에 다 보일 만한 크기 (가장 작게 줄였을 때) / 처음 열 때 보이는 폭 */
    val span: Float = if (schematic) 50_000f else 160_000f
    val startSpan: Float = if (schematic) 15_000f else 20_000f
    /** 한강 띠 두께 */
    val riverWidth: Float = if (schematic) 620f else 950f

    /** 한강 가운데 선 */
    val riverXs: FloatArray = schem?.riverXs ?: FloatArray(HAN_RIVER.size / 2) { wx(HAN_RIVER[it * 2]) }
    val riverYs: FloatArray = schem?.riverYs ?: FloatArray(HAN_RIVER.size / 2) { wy(HAN_RIVER[it * 2 + 1]) }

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
 * 수도권 전체 노선도. [schematic]이면 반듯하게 다시 그린 노선도, 아니면 실제 위치 지도.
 * - 두 손가락으로 확대·이동, 두 번 누르면 확대, 역을 누르면 자세히
 * - 흰 동그라미 = 갈아타는 역, 파란 띠 = 한강
 * - 목적지가 있으면 경로를 굵게, 환승역에 '환승' 표시
 * - 위쪽 노선 칩을 누르면 그 노선만 또렷하게 (어디서 갈아타는지 보기 좋게)
 */
@Composable
fun NetworkMapView(
    repo: StationRepository,
    schematic: Boolean,
    pad: PaddingValues,
    liveStation: Station?,
    destination: String?,
    plan: RoutePlan?,
    header: @Composable () -> Unit,
    onPick: (Station) -> Unit,
) {
    val ctx = LocalContext.current
    val model = remember(repo, schematic) { NetworkModel(repo, if (schematic) SchematicLayout.get(ctx) else null) }
    val density = LocalDensity.current
    // 역 이름은 휴대폰 기본 글자 붓(Paint)으로 직접 그림: 테두리(바탕색) → 글자, 지도 앱들이 쓰는 방식
    val labelPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            strokeJoin = android.graphics.Paint.Join.ROUND
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
    }
    val boldFace = remember { android.graphics.Typeface.DEFAULT_BOLD }
    val mediumFace = remember { android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(0f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var highlight by rememberSaveable { mutableStateOf<String?>(null) }
    var showHint by rememberSaveable { mutableStateOf(true) }
    // 위(제목·칩) / 아래(경로 카드)에 가려지는 높이 → 지도 가운데를 그 사이로
    var topH by remember { mutableIntStateOf(0) }
    var botH by remember { mutableIntStateOf(0) }
    val padBottomPx = with(density) { pad.calculateBottomPadding().toPx() + 10.dp.toPx() }
    val sidePx = with(density) { 12.dp.toPx() }
    val buttonsPx = with(density) { 76.dp.toPx() }

    // 화면 크기에 맞춘 확대 한계 (제스처 안에서도 늘 지금 크기로 계산)
    fun minScale() = if (size.width > 0) size.width / model.span else 0.001f
    fun maxScale() = if (size.width > 0) size.width / 1_200f else 1f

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
    val routeAll: Set<MapStop> = remember(plan) {
        plan?.segments?.flatMap { seg -> seg.stations.mapNotNull { model.stopOf(it) } }?.toHashSet() ?: emptySet()
    }
    val liveStop = liveStation?.let { model.stopOf(it) }
    val destStop = destination?.let { d -> model.stops.firstOrNull { it.name == d } }

    val hasBottom = (plan != null && !plan.isArrived && highlight == null) || highlight != null || showHint
    fun viewTop() = topH.toFloat()
    fun viewBottom() = (size.height - (if (hasBottom) botH else 0) - padBottomPx).coerceAtLeast(viewTop() + 100f)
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
        if (size.width == 0 || topH == 0) return@LaunchedEffect
        if (scale == 0f) {
            scale = size.width / model.startSpan
            val focus = liveStop ?: destStop
            if (plan != null && !plan.isArrived) fitRoute() else centerOn(focus?.x ?: 0f, focus?.y ?: 0f)
        }
    }

    val light = SubwayPalette.light
    val bg = SubwayPalette.Navy
    val textColor = SubwayPalette.Text
    val river = if (light) Color(0xFFCFE4F6) else Color(0xFF12304D)
    val riverText = if (light) Color(0xFF5B8DB8) else Color(0xFF4C7BA8)
    val green = SubwayPalette.Green
    val amber = SubwayPalette.Amber
    val blue = SubwayPalette.Blue
    val bgArgb = bg.toArgb()
    val textArgb = textColor.toArgb()
    val riverTextArgb = riverText.toArgb()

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
            // 반듯한 노선도를 멀리서 볼 때는 선·동그라미를 가늘게 (역이 촘촘해서 뭉치지 않게)
            val small = model.schematic && kmDp < FAR_KM_DP * 2.5f
            val lineW = (scale * 140f).coerceIn((if (small) 2.2f else 3.5f).dp.toPx(), 9.dp.toPx())
            val casing = lineW + 3.dp.toPx()
            val routeOn = plan != null && !plan.isArrived && highlight == null

            fun sx(x: Float) = x * scale + offset.x
            fun sy(y: Float) = y * scale + offset.y

            // 0) 한강
            drawSmooth(model.riverXs, model.riverYs, false, ::sx, ::sy, river, max(scale * model.riverWidth, 10.dp.toPx()))

            // 1) 노선 선
            if (model.schematic) {
                // 반듯한 노선도: 곧은 선 + 둥근 꺾임, 같이 달리는 노선은 나란히
                val corner = 7.dp.toPx()
                val gapUnit = lineW * 1.08f
                val dimA = if (highlight != null) 0.16f else 0.3f
                fun isDim(l: MapLine) = (highlight != null && l.family != highlight) || (highlight == null && routeOn)
                for (l in model.lines) if (isDim(l)) {
                    drawStraight(l.xs, l.ys, l.slots, l.closed, ::sx, ::sy, l.color.copy(alpha = dimA), lineW * 0.8f, gapUnit, corner)
                }
                // 테두리를 전부 먼저 깔고 → 색 선 (나란한 선끼리 끊기지 않게)
                for (l in model.lines) if (!isDim(l)) {
                    drawStraight(l.xs, l.ys, l.slots, l.closed, ::sx, ::sy, bg, casing, gapUnit, corner)
                }
                for (l in model.lines) if (!isDim(l)) {
                    drawStraight(l.xs, l.ys, l.slots, l.closed, ::sx, ::sy, l.color, lineW, gapUnit, corner)
                }
            } else for (l in model.lines) {
                val dim = (highlight != null && l.family != highlight) || (highlight == null && routeOn)
                if (dim) {
                    drawSmooth(l.xs, l.ys, l.closed, ::sx, ::sy, l.color.copy(alpha = if (highlight != null) 0.16f else 0.3f), lineW * 0.8f)
                } else {
                    drawSmooth(l.xs, l.ys, l.closed, ::sx, ::sy, bg, casing)
                    drawSmooth(l.xs, l.ys, l.closed, ::sx, ::sy, l.color, lineW)
                }
            }
            // 2) 경로 (굵게)
            if (routeOn) {
                for (seg in plan!!.segments) {
                    val pts = seg.stations.mapNotNull { model.stopOf(it) }
                    if (pts.size < 2) continue
                    val xs = FloatArray(pts.size) { pts[it].x }
                    val ys = FloatArray(pts.size) { pts[it].y }
                    if (model.schematic) {
                        val corner = 7.dp.toPx()
                        drawStraight(xs, ys, null, false, ::sx, ::sy, if (light) Color.White else bg, lineW * 1.8f + 4.dp.toPx(), 0f, corner)
                        drawStraight(xs, ys, null, false, ::sx, ::sy, parseLineColor(seg.colorHex), lineW * 1.8f, 0f, corner)
                    } else {
                        drawSmooth(xs, ys, false, ::sx, ::sy, if (light) Color.White else bg, lineW * 1.8f + 4.dp.toPx())
                        drawSmooth(xs, ys, false, ::sx, ::sy, parseLineColor(seg.colorHex), lineW * 1.8f)
                    }
                }
            }

            // 3) 역 표시
            val margin = 40.dp.toPx()
            val vis = Rect(-margin, -margin, size.width + margin, size.height + margin)
            val showDots = kmDp >= DETAIL_KM_DP
            val routeSet = routeStops.map { it.first }.toHashSet()
            // 역 표시 자리 (이름이 역 동그라미를 덮지 않게)
            val marks = ArrayList<Rect>()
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
                    // 환승역: 노선마다 실제 역 자리에 흰 동그라미, 서로 떨어져 있으면 알약 모양으로 이음 (선 위에 정확히)
                    val r = lineW * 0.9f + (if (small) 0.8f else 2f).dp.toPx()
                    val a = if (dim) 0.35f else 1f
                    val dark = Color(0xFF111827).copy(alpha = a)
                    val white = Color.White.copy(alpha = a)
                    val ring = (if (small) 1.2f else 2f).dp.toPx()
                    if (model.schematic) for (k in s.pxs.indices) {
                        marks += Rect(Offset(sx(s.pxs[k]), sy(s.pys[k])), r + ring * 0.5f)
                    }
                    for (k in 1 until s.pxs.size) {
                        val p0 = Offset(sx(s.pxs[k - 1]), sy(s.pys[k - 1]))
                        val p1 = Offset(sx(s.pxs[k]), sy(s.pys[k]))
                        drawLine(dark, p0, p1, strokeWidth = (r + ring) * 2, cap = StrokeCap.Round)
                    }
                    for (k in s.pxs.indices) drawCircle(dark, r + ring, Offset(sx(s.pxs[k]), sy(s.pys[k])))
                    for (k in 1 until s.pxs.size) {
                        val p0 = Offset(sx(s.pxs[k - 1]), sy(s.pys[k - 1]))
                        val p1 = Offset(sx(s.pxs[k]), sy(s.pys[k]))
                        drawLine(white, p0, p1, strokeWidth = r * 2, cap = StrokeCap.Round)
                    }
                    for (k in s.pxs.indices) drawCircle(white, r, Offset(sx(s.pxs[k]), sy(s.pys[k])))
                } else if (showDots || (highlight != null && relevant && kmDp >= MID_KM_DP)) {
                    val c = parseLineColor(s.stations.first().colorHex)
                    val r = lineW * 0.5f + 1.dp.toPx()
                    val q = Offset(sx(s.pxs.firstOrNull() ?: s.x), sy(s.pys.firstOrNull() ?: s.y))
                    if (model.schematic) marks += Rect(q, r)
                    drawCircle(Color.White.copy(alpha = if (dim) 0.35f else 1f), r, q)
                    drawCircle(c.copy(alpha = if (dim) 0.3f else 1f), r, q, style = Stroke(1.8.dp.toPx()))
                }
            }
            // 지금 역 · 목적지 고리
            liveStop?.let { drawCircle(green, lineW + 7.dp.toPx(), Offset(sx(it.x), sy(it.y)), style = Stroke(3.5.dp.toPx())) }
            destStop?.let { drawCircle(amber, lineW + 7.dp.toPx(), Offset(sx(it.x), sy(it.y)), style = Stroke(3.5.dp.toPx())) }

            // 4) 이름: 위·아래 카드와 오른쪽 단추 밑에는 두지 않음 (가려져서 안 보이니까)
            val btnH = (52 * 3 + 10 * 2).dp.toPx()
            val placed = arrayListOf(
                Rect(0f, 0f, size.width.toFloat(), topH.toFloat()),
                Rect(size.width - buttonsPx + 4.dp.toPx(), size.height / 2f - btnH / 2, size.width.toFloat(), size.height / 2f + btnH / 2),
                Rect(0f, size.height - (if (hasBottom) botH else 0) - padBottomPx, size.width.toFloat(), size.height.toFloat()),
            )
            val nc = drawContext.canvas.nativeCanvas
            val tp = labelPaint
            val haloW = 4.dp.toPx()

            /** 글자 종류: 0 갈아타는 역(굵게 15), 1 일반 역(13), 2 색 바탕 표시(굵게 13) */
            fun font(kind: Int) {
                tp.textSize = (if (kind == 0) 15.sp else 13.sp).toPx()
                tp.typeface = if (kind == 1) mediumFace else boldFace
                tp.letterSpacing = 0f
            }

            /** 글자 붙이기: 오른쪽 → 왼쪽 → 위 → 아래 중 빈 곳. [pill]이면 색 바탕 + 흰 글자, 아니면 바탕색 테두리 + 글자 */
            fun place(stop: MapStop, text: String, kind: Int, gap: Float, pill: Color? = null, alpha: Float = 1f): Boolean {
                font(kind)
                val fm = tp.fontMetrics
                val tw = tp.measureText(text)
                val th = fm.descent - fm.ascent
                val px = sx(stop.x)
                val py = sy(stop.y)
                val padH = if (pill != null) 7.dp.toPx() else haloW / 2
                val padV = if (pill != null) 3.dp.toPx() else 0f
                val w = tw + padH * 2
                val h = th + padV * 2
                val cands = listOf(
                    Offset(px + gap, py - h / 2), Offset(px - gap - w, py - h / 2),
                    Offset(px - w / 2, py - gap - h), Offset(px - w / 2, py + gap),
                )
                for (c in cands) {
                    val r = Rect(c, Size(w, h))
                    // 화면 밖으로 잘리는 자리는 쓰지 않음
                    if (r.left < 0 || r.right > size.width || r.top < 0 || r.bottom > size.height) continue
                    if (placed.any { it.overlaps(r) }) continue
                    placed += r
                    val bx = r.left + padH
                    val by = r.top + padV - fm.ascent
                    val a = (alpha * 255).toInt().coerceIn(0, 255)
                    if (pill != null) {
                        drawRoundRect(pill, r.topLeft, r.size, CornerRadius(h / 2, h / 2), alpha = alpha)
                        tp.style = android.graphics.Paint.Style.FILL
                        tp.color = android.graphics.Color.WHITE
                        tp.alpha = a
                        nc.drawText(text, bx, by, tp)
                    } else {
                        tp.style = android.graphics.Paint.Style.STROKE
                        tp.strokeWidth = haloW
                        tp.color = bgArgb
                        tp.alpha = a
                        nc.drawText(text, bx, by, tp)
                        tp.style = android.graphics.Paint.Style.FILL
                        tp.color = textArgb
                        tp.alpha = a
                        nc.drawText(text, bx, by, tp)
                    }
                    return true
                }
                return false
            }
            val gap = lineW + 8.dp.toPx()
            fun inView(s: MapStop) = vis.contains(Offset(sx(s.x), sy(s.y)))

            // 먼저: 지금 역 · 목적지 · 경로의 출발/환승/도착
            liveStop?.let { s -> if (inView(s)) place(s, "지금 ${s.name}", 2, gap, green) }
            if (routeOn) {
                for ((s, kind) in routeStops) {
                    if (s === liveStop || !inView(s)) continue
                    val (label, c) = when (kind) {
                        0 -> "출발 ${s.name}" to green
                        1 -> "환승 ${s.name}" to blue
                        else -> "도착 ${s.name}" to amber
                    }
                    place(s, label, 2, gap, c)
                }
            } else {
                destStop?.let { s -> if (s !== liveStop && inView(s)) place(s, "목적지 ${s.name}", 2, gap, amber) }
            }
            // 나머지 이름은 역 동그라미를 덮지 않게
            placed += marks
            // 다음: 갈아타는 역 (노선 많은 역부터)
            if (kmDp >= FAR_KM_DP) {
                val trans = model.stops.filter { it.isTransfer && it !== liveStop && it !== destStop && it !in routeSet }
                    .filter { highlight == null || highlight in it.families }
                    .filter { kmDp >= MID_KM_DP || it.families.size >= 3 || highlight != null }
                    .sortedByDescending { it.families.size }
                for (s in trans) {
                    if (!inView(s)) continue
                    place(s, s.name, 0, gap, alpha = if (routeOn && s !in routeAll) 0.55f else 1f)
                }
            }
            // 그다음: 나머지 역 (가까이 확대했을 때, 또는 고른 노선)
            if (showDots || (highlight != null && kmDp >= MID_KM_DP)) {
                for (s in model.stops) {
                    if (s.isTransfer || s === liveStop || s === destStop || s in routeSet) continue
                    if (highlight != null && highlight !in s.families && !showDots) continue
                    if (!inView(s)) continue
                    place(s, s.name, 1, lineW * 0.5f + 6.dp.toPx(), alpha = if (routeOn && s !in routeAll) 0.55f else 1f)
                }
            }
            // 마지막: '한강' 글자 (빈 곳이 있으면)
            if (kmDp in 4f..90f) {
                tp.textSize = 14.sp.toPx()
                tp.typeface = boldFace
                tp.letterSpacing = 0.45f
                tp.style = android.graphics.Paint.Style.FILL
                tp.color = riverTextArgb
                val fm = tp.fontMetrics
                val tw = tp.measureText("한강")
                val th = fm.descent - fm.ascent
                val n = model.riverXs.size
                for (frac in listOf(0.42f, 0.72f, 0.18f)) {
                    val i = (n * frac).toInt().coerceIn(0, n - 1)
                    val c = Offset(sx(model.riverXs[i]) - tw / 2f, sy(model.riverYs[i]) - th / 2f)
                    val r = Rect(c, Size(tw, th))
                    if (r.left < 0 || r.right > size.width || placed.any { it.overlaps(r) }) continue
                    placed += r
                    nc.drawText("한강", c.x, c.y - fm.ascent, tp)
                    break
                }
                tp.letterSpacing = 0f
            }
        }

        // ── 위: 제목 · 노선 칩 (바탕을 채워서 글자가 지도와 섞이지 않게)
        Column(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { topH = it.height },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(SubwayPalette.Navy)
                    .padding(top = pad.calculateTopPadding() + 8.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp)) { header() }
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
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
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .background(Brush.verticalGradient(listOf(SubwayPalette.Navy, Color.Transparent))),
            )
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
                    scale = max(scale, size.width / (model.startSpan * 0.6f)).coerceIn(minScale(), maxScale())
                    centerOn(f.x, f.y)
                } else {
                    scale = (size.width / model.startSpan).coerceIn(minScale(), maxScale())
                    centerOn(0f, 0f)
                }
            }
        }

        // ── 아래: 경로 · 환승 요약 / 고른 노선 / 보는 법 (닫을 수 있음)
        if (hasBottom) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = pad.calculateBottomPadding() + 10.dp)
                    .onSizeChanged { botH = it.height }
                    .clip(RoundedCornerShape(22.dp))
                    .background(SubwayPalette.Card)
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
                            color = SubwayPalette.Text,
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
                                    color = SubwayPalette.Text,
                                )
                            }
                        }
                    }
                } else if (highlight != null) {
                    val f = highlight!!
                    val transfers = model.stops.filter { it.isTransfer && f in it.families }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LineBadge(f, repo.familyColor(f), 26.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "${StationRepository.familyLabel(f)} · 갈아타는 역 ${transfers.size}곳",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = SubwayPalette.Text,
                        )
                    }
                    Text(
                        "흰 동그라미에서 갈아타요. 역을 누르면 어떤 노선으로 갈아탈 수 있는지 나와요.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SubwayPalette.SubText,
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "⚪ 흰 동그라미 = 갈아타는 역",
                            style = MaterialTheme.typography.titleSmall,
                            color = SubwayPalette.Text,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "✕",
                            style = MaterialTheme.typography.titleMedium,
                            color = SubwayPalette.SubText,
                            modifier = Modifier.clip(CircleShape).clickable { showHint = false }.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 확대 정도 기준: 1km가 화면에서 몇 dp인지 */
private const val FAR_KM_DP = 6f
private const val MID_KM_DP = 22f
private const val DETAIL_KM_DP = 60f

/**
 * 역을 지나는 부드러운 선 (캣멀-롬 곡선). 꺾이는 곳이 둥글어져 노선도처럼 보이고, 역 점은 선 위에 그대로 있음.
 * 역 사이가 들쭉날쭉한 곳에서 선이 튀지 않게 굽는 정도를 구간 길이에 맞춰 줄임.
 */
private fun DrawScope.drawSmooth(
    xs: FloatArray, ys: FloatArray, closed: Boolean,
    sx: (Float) -> Float, sy: (Float) -> Float, color: Color, width: Float,
) {
    val n = xs.size
    if (color.alpha <= 0f || n < 2) return
    val px = FloatArray(n) { sx(xs[it]) }
    val py = FloatArray(n) { sy(ys[it]) }
    val path = Path()
    path.moveTo(px[0], py[0])
    val segs = if (closed) n else n - 1
    for (i in 0 until segs) {
        val i0 = if (i == 0) (if (closed) n - 1 else 0) else i - 1
        val i1 = i
        val i2 = (i + 1) % n
        val i3 = if (i + 2 < n) i + 2 else if (closed) (i + 2) % n else n - 1
        val segLen = hypot(px[i2] - px[i1], py[i2] - py[i1])
        if (segLen < 0.5f) continue
        var t1x = (px[i2] - px[i0]) * TENSION
        var t1y = (py[i2] - py[i0]) * TENSION
        var t2x = (px[i3] - px[i1]) * TENSION
        var t2y = (py[i3] - py[i1]) * TENSION
        val l1 = hypot(t1x, t1y)
        val l2 = hypot(t2x, t2y)
        val cap = segLen * 0.4f
        if (l1 > cap) { t1x *= cap / l1; t1y *= cap / l1 }
        if (l2 > cap) { t2x *= cap / l2; t2y *= cap / l2 }
        path.cubicTo(px[i1] + t1x, py[i1] + t1y, px[i2] - t2x, py[i2] - t2y, px[i2], py[i2])
    }
    if (closed) path.close()
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private const val TENSION = 1f / 6f

/**
 * 반듯한 노선도용 선: 역과 역 사이는 곧게, 꺾이는 곳만 둥글게.
 * [slots]가 있으면 구간마다 옆으로 [unit] × 칸 수만큼 비켜서 (같이 달리는 노선과 나란히) 그림.
 */
private fun DrawScope.drawStraight(
    xs: FloatArray, ys: FloatArray, slots: FloatArray?, closed: Boolean,
    sx: (Float) -> Float, sy: (Float) -> Float, color: Color, width: Float, unit: Float, corner: Float,
) {
    val n = xs.size
    if (color.alpha <= 0f || n < 2) return
    val px = FloatArray(n) { sx(xs[it]) }
    val py = FloatArray(n) { sy(ys[it]) }
    val segs = if (closed) n else n - 1
    // 구간마다 방향(단위)과 옆 방향
    val dx = FloatArray(segs)
    val dy = FloatArray(segs)
    for (i in 0 until segs) {
        val j = (i + 1) % n
        val l = hypot(px[j] - px[i], py[j] - py[i]).coerceAtLeast(0.001f)
        dx[i] = (px[j] - px[i]) / l
        dy[i] = (py[j] - py[i]) / l
    }
    if (slots != null && unit > 0f) {
        val ox = FloatArray(n)
        val oy = FloatArray(n)
        for (v in 0 until n) {
            val prev = if (v > 0) v - 1 else if (closed) segs - 1 else -1
            val next = if (v < segs) v else -1
            if (prev >= 0 && next >= 0) {
                val s1 = slots[prev] * unit
                val s2 = slots[next] * unit
                val n1x = -dy[prev]; val n1y = dx[prev]
                val n2x = -dy[next]; val n2y = dx[next]
                val dot = n1x * n2x + n1y * n2y
                if (s1 == s2 && dot > -0.3f) {
                    // 같은 칸: 꺾이는 곳에서도 간격이 일정하게 (모서리 맞춤)
                    val k = s1 / (1f + dot)
                    ox[v] = (n1x + n2x) * k; oy[v] = (n1y + n2y) * k
                } else {
                    ox[v] = (n1x * s1 + n2x * s2) / 2f; oy[v] = (n1y * s1 + n2y * s2) / 2f
                }
            } else {
                val sgi = if (prev >= 0) prev else next
                val so = slots[sgi] * unit
                ox[v] = -dy[sgi] * so; oy[v] = dx[sgi] * so
            }
        }
        for (v in 0 until n) { px[v] += ox[v]; py[v] += oy[v] }
        for (i in 0 until segs) {
            val j = (i + 1) % n
            val l = hypot(px[j] - px[i], py[j] - py[i]).coerceAtLeast(0.001f)
            dx[i] = (px[j] - px[i]) / l
            dy[i] = (py[j] - py[i]) / l
        }
    }
    fun segLen(i: Int): Float { val j = (i + 1) % n; return hypot(px[j] - px[i], py[j] - py[i]) }
    val path = Path()
    /** v번째 점의 꺾임을 둥글게 (들어오는 구간 a, 나가는 구간 b) */
    fun cornerAt(v: Int, a: Int, b: Int) {
        val cross = dx[a] * dy[b] - dy[a] * dx[b]
        val dot = dx[a] * dx[b] + dy[a] * dy[b]
        if (kotlin.math.abs(cross) < 0.02f && dot > 0f) { path.lineTo(px[v], py[v]); return }
        val r = min(corner, min(segLen(a), segLen(b)) * 0.35f)
        path.lineTo(px[v] - dx[a] * r, py[v] - dy[a] * r)
        path.quadraticTo(px[v], py[v], px[v] + dx[b] * r, py[v] + dy[b] * r)
    }
    if (closed) {
        // 마지막 구간 가운데에서 시작해서 한 바퀴
        val m0x = (px[n - 1] + px[0]) / 2f
        val m0y = (py[n - 1] + py[0]) / 2f
        path.moveTo(m0x, m0y)
        for (v in 0 until n) cornerAt(v, if (v == 0) segs - 1 else v - 1, v)
        path.close()
    } else {
        path.moveTo(px[0], py[0])
        for (v in 1 until n - 1) cornerAt(v, v - 1, v)
        path.lineTo(px[n - 1], py[n - 1])
    }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
private fun MapChip(label: String, colorHex: String?, on: Boolean, onClick: () -> Unit) {
    val c = colorHex?.let { parseLineColor(it) } ?: SubwayPalette.Blue
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (on) c.copy(alpha = 0.28f) else SubwayPalette.CardHigh)
            .border(1.5.dp, if (on) c else Color.Transparent, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (colorHex != null) {
            LineBadge(label, colorHex, 24.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                StationRepository.familyLabel(label),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                color = SubwayPalette.Text,
            )
        } else {
            Text(
                "🗺️ $label",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                color = SubwayPalette.Text,
            )
        }
    }
}

@Composable
private fun MapButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(SubwayPalette.Card)
            .border(1.dp, SubwayPalette.Line, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = SubwayPalette.Text)
    }
}
