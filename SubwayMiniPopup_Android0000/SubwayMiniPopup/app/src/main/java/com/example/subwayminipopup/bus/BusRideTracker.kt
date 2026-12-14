package com.example.subwayminipopup.bus

import com.example.subwayminipopup.data.DestinationAlertLevel
import com.example.subwayminipopup.data.Fix
import com.example.subwayminipopup.data.SubwayRouteState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 버스 타고 가는 동안 지금 어디쯤인지 계산.
 * 정류장 순서대로 이은 선 위에 내 위치를 올려서 '몇 번째 정류장을 지나 얼마나 왔는지'를 셈.
 * - 버스는 땅 위라 위치가 잘 잡혀서 지하철처럼 시간으로 추정할 필요가 거의 없음
 * - 버스가 정류장에 안 서고 지나가도(내리는 사람이 없으면) 위치로 세니까 괜찮음
 * - 내릴 곳 1정거장 전이면 '하차 벨' 알림
 */
class BusRideTracker(val ride: BusRide, var alertStopsBefore: Int = 2) {

    private val stops = ride.stops
    private val n = stops.size
    /** 내릴 곳 조금 뒤까지만 봄 (지나쳤는지 알려고) */
    private val lastIdx = min(n - 1, ride.alightIndex + 3)
    private val firstIdx = max(0, ride.boardIndex - 3)
    private val segLen = DoubleArray(max(0, n - 1)) { BusGeo.meters(stops[it].lat, stops[it].lng, stops[it + 1].lat, stops[it + 1].lng) }
    /** 노선 처음부터 각 정류장까지 거리(m) */
    private val along = DoubleArray(n).also { a -> for (i in 1 until n) a[i] = a[i - 1] + segLen[i - 1] }

    /** 정류장 번호 + 다음 정류장까지 간 비율 (예: 5.4 = 5번 정류장을 지나 40%) */
    var progress: Double = ride.boardIndex.toDouble()
        private set
    var boarded = false
        private set
    private var lastFixMs = 0L
    private var offCount = 0
    private var pendingJump: Double? = null
    private var speedEma: Double? = null
    private var lastAlongM: Double? = null
    private var lastAlongMs = 0L

    /** 기다리는 동안 보여줄 이 노선 도착 정보 ("3분 후 · 2정거장 전") */
    var waitingInfo: String? = null
    private var offRoute = false
    private var signalWeak = false

    val isWaiting: Boolean get() = !boarded
    val isOffRoute: Boolean get() = offRoute
    /** 최근 위치가 이 노선에서 얼마나 떨어져 있었는지 (평균, m). 여러 버스 중 탄 버스 고르기용 */
    var distEma: Double = 0.0
        private set

    fun onFix(fix: Fix): SubwayRouteState {
        lastFixMs = fix.timeMs
        signalWeak = false
        val acc = (fix.accuracyM ?: 20f).toDouble().coerceIn(5.0, 120.0)
        val k0 = floor(progress).toInt()
        // 1) 지금 근처 구간에서 찾기
        var best = nearest(fix, max(firstIdx, k0 - 1), min(lastIdx - 1, k0 + 8))
        // 2) 없으면 내 구간 전체에서 (중간부터 켰거나 신호가 오래 끊겼을 때)
        if (best == null || best.second > threshold(best.first.toInt()) + acc) {
            nearest(fix, firstIdx, lastIdx - 1)?.let { if (best == null || it.second < best!!.second) best = it }
        }
        val b = best
        val d = b?.second ?: 999.0
        distEma = if (distEma == 0.0) d else distEma * 0.7 + d * 0.3
        if (b == null || b.second > threshold(b.first.toInt()) + acc * 1.5) {
            offCount++
            offRoute = offCount >= 3
            return state(fix.timeMs)
        }
        offCount = 0
        offRoute = false
        val p = b.first
        when {
            p < progress - 0.15 -> Unit // 뒤로 가는 건 흔들림으로 봄
            p > progress + 5 -> {
                // 갑자기 많이 앞서면 두 번 연속일 때만 믿음
                val pj = pendingJump
                if (pj != null && kotlin.math.abs(pj - p) < 1.5) {
                    progress = p
                    pendingJump = null
                } else pendingJump = p
            }
            else -> {
                progress = max(progress, p)
                pendingJump = null
            }
        }
        // 속도 (노선을 따라 간 거리로)
        val a = alongAt(progress)
        val la = lastAlongM
        if (la != null && fix.timeMs > lastAlongMs) {
            val dt = (fix.timeMs - lastAlongMs) / 1000.0
            if (dt in 2.0..120.0) {
                val v = ((a - la) / dt).coerceIn(0.0, 25.0)
                speedEma = speedEma?.let { it * 0.8 + v * 0.2 } ?: v
            }
        }
        lastAlongM = a
        lastAlongMs = fix.timeMs
        if (!boarded) {
            val moved = a - along[ride.boardIndex]
            val fast = (fix.speedMps ?: 0f) > 4f
            if (moved > 150 || (moved > 40 && fast)) boarded = true
        }
        return state(fix.timeMs)
    }

    /** 위치가 한동안 안 오면 '신호 약함' */
    fun tick(nowMs: Long): SubwayRouteState? {
        val weak = lastFixMs != 0L && nowMs - lastFixMs > SIGNAL_WEAK_MS
        if (weak == signalWeak) return null
        signalWeak = weak
        return state(nowMs)
    }

    private fun threshold(seg: Int): Double {
        val len = segLen.getOrElse(seg) { 300.0 }
        return max(ON_ROUTE_M, min(400.0, len * 0.4))
    }

    private fun alongAt(p: Double): Double {
        val k = floor(p).toInt().coerceIn(0, max(0, n - 2))
        val t = (p - k).coerceIn(0.0, 1.0)
        return along[k] + segLen.getOrElse(k) { 0.0 } * t
    }

    /** 구간 [lo, hi] 중 가장 가까운 곳: (진행값, 거리m) */
    private fun nearest(fix: Fix, lo: Int, hi: Int): Pair<Double, Double>? {
        if (hi < lo || n < 2) return null
        val cosLat = cos(Math.toRadians(fix.lat))
        fun xy(lat: Double, lng: Double) = Pair((lng - fix.lng) * 111_320.0 * cosLat, (lat - fix.lat) * 110_540.0)
        var bestP: Double? = null
        var bestD = Double.MAX_VALUE
        for (j in lo..hi) {
            val (ax, ay) = xy(stops[j].lat, stops[j].lng)
            val (bx, by) = xy(stops[j + 1].lat, stops[j + 1].lng)
            val vx = bx - ax
            val vy = by - ay
            val l2 = vx * vx + vy * vy
            val t = if (l2 < 1e-6) 0.0 else ((-ax) * vx + (-ay) * vy) / l2
            val tc = t.coerceIn(0.0, 1.0)
            val d = hypot(ax + vx * tc, ay + vy * tc)
            // 같은 거리면 앞쪽(진행 방향) 구간을 고름
            if (d < bestD - 1.0 || (d < bestD + 1.0 && bestP != null && j + tc > bestP)) {
                bestD = d
                bestP = j + tc
            }
        }
        return bestP?.let { it to bestD }
    }

    fun state(nowMs: Long): SubwayRouteState {
        val k = floor(progress).toInt().coerceIn(0, max(0, n - 2))
        val t = (progress - k).coerceIn(0.0, 1.0)
        val seg = segLen.getOrElse(k) { 0.0 }
        val toK = t * seg
        val toNext = (1 - t) * seg
        val atNext = toNext < AT_STOP_M && k + 1 < n
        val cur = if (atNext) k + 1 else k
        val distToCur = if (atNext) toNext else toK
        val percent = if (atNext) 0 else (t * 100).toInt().coerceIn(0, 100)

        val alight = ride.alightIndex
        val dAlight = along[alight] - alongAt(progress)
        val stopsLeft = alight - cur
        val level = when {
            !boarded && cur <= ride.boardIndex -> DestinationAlertLevel.NONE
            dAlight < -PASSED_M -> DestinationAlertLevel.PASSED
            dAlight <= ARRIVED_M -> DestinationAlertLevel.ARRIVED
            stopsLeft in 1..max(1, alertStopsBefore) -> DestinationAlertLevel.APPROACHING
            else -> DestinationAlertLevel.NONE
        }
        val speed = (speedEma ?: DEFAULT_SPEED).coerceIn(3.0, 12.0)
        val minutes = if (dAlight > 0) ((dAlight / speed) / 60.0).let { kotlin.math.ceil(it).toInt().coerceAtLeast(1) } else 0
        val eta = if (dAlight > 0) etaFormat.format(Date(nowMs + minutes * 60_000L)) else null

        val status = when {
            offRoute -> "⚠️ 노선에서 벗어난 것 같아요 · 다른 버스인지 확인하세요"
            signalWeak -> "📡 위치 신호가 약해요"
            !boarded -> "🚏 ${ride.board.name}에서 ${ride.route.name}번 기다리는 중" + (waitingInfo?.let { " · $it" } ?: "")
            level == DestinationAlertLevel.APPROACHING && stopsLeft == 1 -> "🔔 다음 정류장에서 내려요 · 하차 벨을 누르세요"
            level == DestinationAlertLevel.APPROACHING -> "🔔 ${stopsLeft}정거장 뒤에 내려요"
            level == DestinationAlertLevel.ARRIVED -> "🎯 ${ride.alight.name} 도착 · 지금 내리세요"
            level == DestinationAlertLevel.PASSED -> "⚠️ 내릴 곳을 지나쳤어요 · 다음 정류장에서 내리세요"
            else -> ""
        }
        val toward = ride.towardName.let { if (it.endsWith("방면")) it else "$it 방면" }
        return SubwayRouteState(
            line = "버스 ${ride.route.name}",
            shortLine = ride.route.name,
            lineColorHex = ride.route.colorHex,
            prevStation = if (cur > 0) ride.stationAt(cur - 1) else null,
            currentStation = ride.stationAt(cur),
            nextStation = if (cur + 1 < n) ride.stationAt(cur + 1) else null,
            directionLabel = toward,
            distanceMeters = distToCur.toInt(),
            progressPercent = percent,
            alertLevel = level,
            destinationName = ride.alight.name,
            remainingStops = stopsLeft.coerceAtLeast(0),
            remainingMinutes = minutes.takeIf { dAlight > 0 },
            etaText = eta,
            isLocked = true,
            isSignalWeak = signalWeak,
            isOutOfRange = offRoute,
            isBus = true,
            busWaiting = !boarded,
            statusMessage = status,
        )
    }

    /** 전광판에서 역 이름 줄을 밀었을 때: 앞뒤 정류장 미리보기 */
    fun previewState(base: SubwayRouteState, offset: Int): SubwayRouteState {
        val cur = (base.currentStation?.seq ?: ride.boardIndex) + offset
        if (cur !in 0 until n) return base
        val left = ride.alightIndex - cur
        return base.copy(
            prevStation = if (cur > 0) ride.stationAt(cur - 1) else null,
            currentStation = ride.stationAt(cur),
            nextStation = if (cur + 1 < n) ride.stationAt(cur + 1) else null,
            isPreviewMode = true,
            progressPercent = 0,
            statusMessage = (if (offset > 0) "▶ ${offset}정거장 뒤" else "◀ ${-offset}정거장 전") +
                if (left > 0) " · 내릴 곳까지 ${left}정거장" else if (left == 0) " · 내릴 곳" else "",
        )
    }

    companion object {
        /** 정류장에 '와 있다'고 보는 거리 */
        const val AT_STOP_M = 35.0
        /** 노선 위에 있다고 보는 기본 거리 (정류장끼리 곧게 이은 선과 실제 길이 조금 다름) */
        const val ON_ROUTE_M = 150.0
        const val ARRIVED_M = 45.0
        const val PASSED_M = 120.0
        /** 시내버스 평균 (정차 포함) 약 16km/h */
        const val DEFAULT_SPEED = 4.5
        const val SIGNAL_WEAK_MS = 30_000L

        private val etaFormat = SimpleDateFormat("HH:mm", Locale.KOREA).apply { timeZone = TimeZone.getTimeZone("Asia/Seoul") }
    }
}
