package com.example.subwayminipopup.location

import com.example.subwayminipopup.data.DestinationAlertLevel
import com.example.subwayminipopup.data.Fix
import com.example.subwayminipopup.data.RouteMode
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.RouteSegment
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.QuickExit
import com.example.subwayminipopup.data.TripExtras
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 위치 → 현재역/다음역/목적지 알림 상태 계산기.
 * 안드로이드 의존성이 없어서 실제 역 데이터로 시뮬레이션 테스트가 가능합니다.
 *
 * 원본 대비 개선점
 * - 알림을 "남은 역 수(경로 기준)"로 판정 → GPS가 한 역을 건너뛰어도 알림 누락 없음
 * - 목적지 통과 / 반대 방향 탑승 감지
 * - 지하 구간에서 신호가 끊기면 역간 소요시간으로 위치 추정 (최대 3역)
 * - 환승역에서 다음 노선으로 자동 전환, 환승 방향·빠른환승 칸 안내
 * - 실제 거리 기반 도착 예정 시각
 */
class SubwayRouteEngine(private val repo: StationRepository) {

    private enum class DirectionSource { NONE, BEARING, STATIONS, ROUTE_GUESS, MANUAL }

    private val pathFinder = SubwayPathFinder(repo)

    var lockedFamily: String? = null
        private set
    var destinationName: String? = null
        private set
    /** 목적지/환승역 몇 정거장 전에 알릴지 (1~3) */
    var alertStopsBefore: Int = 1
        set(value) { field = value.coerceIn(1, 3) }

    /** 경로 고르는 방식 (빠른 길 / 환승 적은 길 / 역 적은 길) */
    var routeMode: RouteMode = RouteMode.FAST
        private set

    fun setRouteMode(mode: RouteMode, nowMs: Long): SubwayRouteState? {
        if (mode != routeMode) {
            routeMode = mode
            resetDestinationTracking()
            if (directionSource == DirectionSource.ROUTE_GUESS) resetDirection()
        }
        return recompute(nowMs)
    }

    /** 목적지별로 '이 길로 고정'한 환승역 (없으면 null → 고르는 방식대로) */
    var viaFor: (String) -> List<String>? = { null }

    private fun planTo(from: Station, dest: String) = pathFinder.plan(from, dest, routeMode, viaFor(dest))

    /** 고정한 길이 바뀌었을 때 다시 계산 */
    fun refreshRoute(nowMs: Long): SubwayRouteState? {
        resetDestinationTracking()
        if (directionSource == DirectionSource.ROUTE_GUESS) resetDirection()
        return recompute(nowMs)
    }

    /** 잠금 호선이 자동으로 바뀌었을 때 (null = 자동 감지로 풀림) */
    var onLockChanged: ((String?) -> Unit)? = null

    private var activeLine: String? = null
    private var confirmed: Station? = null
    private var prevConfirmed: Station? = null
    private var direction = 0
    private var directionSource = DirectionSource.NONE

    private var lastFix: Fix? = null
    private var lastFixWallMs = 0L
    /** 마지막 실제 위치에서 현재역→다음역 진행률 (0~1) */
    private var lastProgressFrac = 0.0
    private var lastRealState = SubwayRouteState()

    // 목적지 추적
    private var lastRemaining: Int? = null
    private var lastRemainingStation: Station? = null
    private var passedDestination = false
    private var transferHoldStation: String? = null

    val hasFix: Boolean get() = lastFix != null

    // ───────────────────────── 설정 ─────────────────────────

    fun setLockedFamily(key: String?, nowMs: Long): SubwayRouteState? {
        val normalized = key?.takeIf { it.isNotBlank() && it != AUTO }
        if (normalized != lockedFamily) {
            lockedFamily = normalized
            activeLine = normalized
            confirmed = null
            prevConfirmed = null
            resetDirection()
            resetDestinationTracking()
        }
        return recompute(nowMs)
    }

    fun setDestination(name: String?, nowMs: Long): SubwayRouteState? {
        val normalized = name?.let { StationRepository.cleanName(it) }?.takeIf { it.isNotBlank() }
        if (normalized != destinationName) {
            destinationName = normalized
            resetDestinationTracking()
            if (directionSource == DirectionSource.ROUTE_GUESS) resetDirection()
        }
        return recompute(nowMs)
    }

    /** 모의 주행 시작 등 완전 초기화 */
    fun reset() {
        activeLine = lockedFamily
        confirmed = null
        prevConfirmed = null
        lastFix = null
        lastFixWallMs = 0L
        lastProgressFrac = 0.0
        lastRealState = SubwayRouteState()
        resetDirection()
        resetDestinationTracking()
    }

    fun reverseDirection(nowMs: Long): SubwayRouteState? {
        direction = if (direction > 0) -1 else 1
        directionSource = DirectionSource.MANUAL
        prevConfirmed = null
        resetDestinationTracking()
        return recompute(nowMs)
    }

    fun recompute(nowMs: Long): SubwayRouteState? {
        val fix = lastFix ?: return null
        return process(fix, nowMs, isNewFix = false)
    }

    // ───────────────────────── 위치 처리 ─────────────────────────

    fun onFix(fix: Fix, nowMs: Long = fix.timeMs): SubwayRouteState = process(fix, nowMs, isNewFix = true)

    private fun process(fix: Fix, nowMs: Long, isNewFix: Boolean): SubwayRouteState {
        if (isNewFix) {
            lastFix = fix
            lastFixWallMs = nowMs
            motionEvents.removeAll { it.atMs < nowMs - 60_000L }
        }
        val all = repo.nearest(fix.lat, fix.lng, null, 12)
        if (all.isEmpty()) return SubwayRouteState(statusMessage = "역 데이터를 불러오지 못했습니다.")

        var candidates = all
        val locked = lockedFamily
        if (locked != null) {
            val lockedCands = repo.nearest(fix.lat, fix.lng, locked, 6)
            val nearestLocked = lockedCands.firstOrNull()?.second ?: Double.MAX_VALUE
            val nearestAll = all.first()
            if (isNewFix && nearestLocked > UNLOCK_FAR_M && nearestAll.second <= ARRIVAL_RADIUS_M &&
                nearestAll.first.shortLine != locked
            ) {
                // 고정한 호선에서 멀리 벗어나 다른 호선 역에 있음 → 자동 감지로 전환
                lockedFamily = null
                activeLine = nearestAll.first.line
                confirmed = null
                prevConfirmed = null
                resetDirection()
                onLockChanged?.invoke(null)
            } else if (lockedCands.isNotEmpty()) {
                candidates = lockedCands
            }
        }

        // 지금 노선의 역과 역 사이를 달리는 중이면, 옆으로 나란히 지나가는 다른 노선 역에 붙지 않음
        // (GTX-A 성남~구성 아래로 수인분당선, 공항철도 영종대교처럼 역 사이가 긴 구간 포함)
        val onSegment = onActiveSegment(fix)
        val (best, bestDist) = (if (onSegment) nearestOnLine(fix, confirmed!!.line) else null) ?: selectBest(candidates)
        if (bestDist > OUT_OF_RANGE_M && !onSegment) {
            val km = String.format(Locale.KOREA, "%.1fkm", bestDist / 1000.0)
            val st = SubwayRouteState(
                line = best.line, shortLine = best.shortLine, lineColorHex = best.colorHex,
                directionLabel = "역 반경 밖",
                distanceMeters = bestDist.toInt(),
                destinationName = destinationName,
                isLocked = lockedFamily != null,
                isOutOfRange = true,
                statusMessage = "가까운 역: ${best.name} ($km) · 역 근처에 가면 자동으로 추적해요",
            )
            if (isNewFix) lastRealState = st
            return st
        }

        if (isNewFix) {
            if (canConfirm(fix, best, bestDist)) {
                val c = confirmed
                when {
                    c == null || c.id == best.id || c.cleanName == best.cleanName -> updateConfirmed(best, nowMs)
                    // 새 역은 위치 두 번 연속으로 확인되면 확정 (한 번 튄 위치로 역이 바뀌지 않게)
                    pendingStationId == best.id -> updateConfirmed(best, nowMs)
                    else -> pendingStationId = best.id
                }
            } else {
                pendingStationId = null
            }
        }

        val current = confirmed ?: best

        // 방향 추정: 실제 이동(역 2곳) > 진행 방위 > 목적지 기준
        // (환승 직후에는 갈아타기 전 열차의 진행 방위가 섞이므로 방위 추정을 쓰지 않음)
        if ((direction == 0 || directionSource == DirectionSource.ROUTE_GUESS) && transferHoldStation == null) {
            val bearing = fix.bearingDeg
            if (bearing != null && (fix.speedMps ?: 0f) > 3f) {
                val d = inferFromBearing(current, bearing.toDouble())
                if (d != 0) {
                    direction = d
                    directionSource = DirectionSource.BEARING
                }
            }
        }
        if (repo.isOneWay(current.line) && direction != 1) {
            // 6호선 응암순환은 한 방향으로만 다님
            direction = 1
            directionSource = DirectionSource.STATIONS
        }
        if (direction == 0) guessDirectionFromRoute(current)

        val next = if (direction != 0) repo.neighbor(current, direction) else null
        val prev = prevConfirmed?.takeIf { it.line == current.line && it.id != current.id }
            ?: if (direction != 0) repo.neighbor(current, -direction) else null

        val distToCurrent = StationRepository.haversineMeters(fix.lat, fix.lng, current.lat, current.lng)
        val raw = if (next != null && distToCurrent > AT_STATION_M) projectRaw(fix, current, next) else 0.0
        val frac = raw.coerceIn(0.0, 1.0)
        if (isNewFix) {
            lastProgressFrac = frac
            lastFixApproaching = raw < -0.05
        }

        // '이 역에 있다'는 확실할 때만 (역 사이 애매한 위치·부정확한 위치로 도착/환승 판정 안 함)
        val atStation = current.id == confirmed?.id && canConfirm(fix, current, distToCurrent)
        // '내리세요'는 열차가 서는 중일 때만 (지하에서 위치가 앞으로 튀는 경우 방지)
        val settled = fix.speedMps?.let { it < ARRIVE_MAX_SPEED_MPS } ?: (distToCurrent <= AT_STATION_M)
        val st = buildState(
            current = current, prev = prev, next = next, progressFrac = frac,
            distToCurrent = distToCurrent, nowMs = nowMs, isNewFix = isNewFix, estimated = false,
            atStation = atStation, canArrive = atStation && settled,
        )
        if (isNewFix) lastRealState = st
        return st
    }

    /**
     * 주기적으로 호출. 마지막 위치가 오래되면(지하 구간) 신호 약함 표시 + 시간 기준 위치 추정.
     * 바뀐 게 없으면 null.
     */
    fun tick(nowMs: Long): SubwayRouteState? {
        if (lastFix == null) return null
        val ageMs = nowMs - lastFixWallMs
        if (ageMs < STALE_MS) return null
        val base = lastRealState
        val cur = confirmed
        val sensor = motionAlive(nowMs)
        val maxAge = if (sensor) MAX_MOTION_ESTIMATE_MS else MAX_ESTIMATE_MS
        if (cur == null || direction == 0 || base.isOutOfRange || ageMs > maxAge) {
            val where = base.currentStation?.let { s ->
                base.nextStation?.let { "${s.name} → ${it.name}" } ?: "${s.name}역 기준"
            } ?: "위치"
            return base.copy(isSignalWeak = true, statusMessage = "📡 지하 구간(신호 약함) · $where 유지 중")
        }
        val secs = ageMs / 1000.0
        val pos = if (sensor) motionPosition(cur, direction, secs, nowMs)
        else walkByTime(cur, direction, lastProgressFrac, secs, 1.0, MAX_ESTIMATE_STATIONS)
        val c = pos.station
        val d = pos.dir
        val t = pos.frac
        val n = pos.next?.first
        val prev = repo.neighbor(c, -d)
        val st = buildState(
            current = c, prev = prev, next = n, progressFrac = t,
            distToCurrent = if (t <= 0.0) 0.0 else Double.MAX_VALUE,
            nowMs = nowMs, isNewFix = false, estimated = pos.passed > 0, dir = d,
            atStation = t <= 0.0, canArrive = t <= 0.0,
        )
        // 움직임으로 센 위치가 목적지이고 열차가 섰음 → 확신은 못 하니 '역 이름 확인' 안내
        val likely = sensor && pos.passed > 0 && t <= 0.0 && st.route?.isArrived == true
        val msg = when {
            likely -> "🔔 목적지 ${destinationName}역에 선 것 같아요 · 역 이름 확인하고 내리세요"
            sensor && pos.passed > 0 && st.alertLevel == DestinationAlertLevel.NONE ->
                "🧭 지하 구간 · 정차 횟수로 위치를 세는 중 · ${st.statusMessage}"
            st.alertLevel == DestinationAlertLevel.NONE && pos.passed == 0 -> "📡 신호 약함 · ${st.statusMessage}"
            else -> st.statusMessage
        }
        return st.copy(
            isSignalWeak = true,
            isMotionCounted = sensor && pos.passed > 0,
            likelyAtDestination = likely,
            statusMessage = msg,
        )
    }

    private class Pos(val station: Station, val dir: Int, val next: Pair<Station, Int>?, val frac: Double, val passed: Int)

    /** 마지막 실제 위치에서 [secs]초 동안, 역간 시간 × [factor] 속도로 갔다고 가정한 위치 */
    private fun walkByTime(cur: Station, dir: Int, t0: Double, secs0: Double, factor: Double, cap: Int): Pos {
        var secs = secs0
        var c: Station = cur
        var d = dir
        var nx: Pair<Station, Int>? = repo.step(c, d)
        var t = t0
        var passed = 0
        while (nx != null) {
            val n = nx.first
            val edge = SubwayPathFinder.rideSeconds(c, n) * factor
            val left = (1.0 - t) * edge
            if (secs < left || passed >= cap) {
                t = (t + secs / edge).coerceAtMost(0.95)
                break
            }
            secs -= left
            c = n
            d = nx.second
            nx = repo.step(c, d)
            t = 0.0
            passed++
        }
        return Pos(c, d, nx, t, passed)
    }

    /**
     * 휴대폰 움직임으로 센 위치: 마지막 실제 위치 뒤로 열차가 선 횟수만큼 역을 지남.
     * 시간으로 봐서 너무 빠르거나(역간 시간 × 0.6보다 빨리) 너무 느린(× 2.5) 값은 그 범위 안으로 맞춤.
     */
    private fun motionPosition(cur: Station, dir: Int, secs: Double, nowMs: Long): Pos {
        val counted = countStations(cur, dir, nowMs)
        val maxN = walkByTime(cur, dir, lastProgressFrac, secs, FAST_FACTOR, MAX_MOTION_STATIONS).passed
        val minN = walkByTime(cur, dir, lastProgressFrac, secs, SLOW_FACTOR, MAX_MOTION_STATIONS).passed
        val n = counted.stations.coerceIn(minN, maxOf(minN, maxN))
        var c = cur
        var d = dir
        repeat(n) {
            val (s, nd) = repo.step(c, d) ?: return@repeat
            c = s
            d = nd
        }
        val nx = repo.step(c, d)
        val frac = if (!motionMovingNow) {
            if (n == 0) lastProgressFrac else 0.0
        } else {
            val since = (nowMs - (counted.departAt ?: lastFixWallMs)) / 1000.0
            val edge = nx?.let { SubwayPathFinder.rideSeconds(c, it.first).toDouble() } ?: 120.0
            val start = if (n == 0 && counted.departAt == null) lastProgressFrac else 0.0
            (start + since / edge).coerceIn(0.05, 0.9)
        }
        return Pos(c, d, nx, frac, n)
    }

    private class Counted(val stations: Int, val departAt: Long?)

    /**
     * 마지막 실제 위치 뒤의 '출발/정차'를 차례로 보며 지난 역 수를 셈.
     * 역을 떠난 뒤 역간 주행 시간의 절반도 안 돼서 선 건 터널 안 신호 대기로 보고 세지 않음.
     */
    private fun countStations(cur: Station, dir: Int, nowMs: Long): Counted {
        val fixAt = lastFixWallMs
        val events = motionEvents.filter { it.atMs > fixAt - 2_000L && it.atMs <= nowMs }.sortedBy { it.atMs }
        var c = cur
        var d = dir
        var n = 0
        // 위치를 받을 때 상태: 역에 서 있음 / 역 사이 / 아직 현재역에 들어오는 중
        val approaching = lastFixApproaching
        var atStation = !approaching && lastProgressFrac < 0.3
        var departAt: Long? = null
        var reachCurrent = approaching
        if (!atStation && !approaching) {
            val next = repo.step(c, d)?.first
            val move = next?.let { (SubwayPathFinder.rideSeconds(c, it) - SubwayPathFinder.DWELL_SEC) * 1000.0 } ?: 0.0
            departAt = fixAt - (lastProgressFrac * move).toLong()
        }
        for (e in events) {
            when (e.kind) {
                TrainMotionDetector.Kind.DEPART -> if (atStation) {
                    departAt = e.atMs
                    atStation = false
                }
                TrainMotionDetector.Kind.STOP -> {
                    if (atStation) continue
                    if (reachCurrent) {
                        // 들어오던 현재역에 선 것
                        reachCurrent = false
                        atStation = true
                        continue
                    }
                    val start = departAt ?: continue
                    val next = repo.step(c, d) ?: continue
                    val move = (SubwayPathFinder.rideSeconds(c, next.first) - SubwayPathFinder.DWELL_SEC) * 1000.0
                    if (e.atMs - start >= move * MIN_EDGE_FRACTION) {
                        c = next.first
                        d = next.second
                        n++
                        atStation = true
                        departAt = null
                        if (n >= MAX_MOTION_STATIONS) break
                    }
                }
            }
        }
        return Counted(n, departAt)
    }

    // ───────────────────────── 움직임 (지하 정거장 세기) ─────────────────────────

    /** 움직임으로 정거장 세기 (설정) */
    var motionCounting: Boolean = true

    private val motionEvents = ArrayList<TrainMotionDetector.Event>()
    private var motionSampleMs = 0L
    private var motionMovingNow = false
    private var lastFixApproaching = false

    fun onMotionEvent(e: TrainMotionDetector.Event) {
        motionEvents += e
        while (motionEvents.size > MAX_MOTION_EVENTS) motionEvents.removeAt(0)
    }

    /** 센서가 살아 있는지 + 지금 달리는 중인지 (주기적으로 알려줌) */
    fun onMotionStatus(moving: Boolean, lastSampleMs: Long) {
        motionMovingNow = moving
        motionSampleMs = lastSampleMs
    }

    private fun motionAlive(nowMs: Long) =
        motionCounting && motionSampleMs > 0 && nowMs - motionSampleMs < MOTION_ALIVE_MS

    // ───────────────────────── 상태 계산 ─────────────────────────

    private fun buildState(
        current: Station,
        prev: Station?,
        next: Station?,
        progressFrac: Double,
        distToCurrent: Double,
        nowMs: Long,
        isNewFix: Boolean,
        estimated: Boolean,
        /** 현재역 노선 기준 진행 방향 (추정 중 노선 끝을 넘어가면 바뀔 수 있음) */
        dir: Int = direction,
        /** 확실히 이 역에 있음 */
        atStation: Boolean,
        /** 목적지 '도착! 내리세요'를 띄워도 됨 */
        canArrive: Boolean,
    ): SubwayRouteState {
        val atCurrent = atStation
        val progress = (progressFrac * 100).roundToInt().coerceIn(0, 99)
        val dirLabel = repo.directionLabel(current.line, dir).let {
            if (it.isEmpty()) "방향 확인 중 (⇄로 직접 지정)" else it
        }

        var alert = DestinationAlertLevel.NONE
        var plan: RoutePlan? = null
        var remainingStops: Int? = null
        var remainingMinutes: Int? = null
        var eta: String? = null
        var tStation: String? = null
        var tLine: String? = null
        var tBound: String? = null
        var tDoor: String? = null
        var stopsToTransfer: Int? = null
        var quick: QuickExit? = null
        var lastNote: String? = null
        var lastUrgent = false

        val dest = destinationName
        if (dest != null) {
            plan = planTo(current, dest)
            // 추천 경로가 '되돌아가라'인데, 지금 방향 그대로 가도 크게 손해가 아니면 그 길로 다시 안내
            if (plan != null && !estimated && next != null) {
                followCurrentDirection(current, next, dest, plan)?.let { plan = it }
            }
            // 같은 선로를 쓰는 갈래(5호선 마천행/하남행, 1호선 경인/경부)는 경로에 맞는 쪽 열차를 탔다고 보고 그 항목을 따라감
            val first = plan?.takeIf { isNewFix && !estimated && !it.startsWithTransfer }?.segments?.firstOrNull()
            if (first != null && first.line != current.line && first.shortLine == current.shortLine &&
                first.from.cleanName == current.cleanName
            ) {
                activeLine = first.line
            }
        }
        if (dest != null && plan != null) {
            val remaining = plan.totalStops
            remainingStops = remaining

            // 확정역이 바뀔 때: 그 사이에 목적지가 있었으면 '지나침', 다시 가까워지면 해제
            if (isNewFix && !estimated) {
                val c = confirmed
                val before = lastRemainingStation
                if (c != null && c.id != before?.id) {
                    // 목적지에 있다가 '왔던 쪽으로' 되돌아간 건(위치 튐) 지나친 게 아님 — 계속 같은 방향으로 갔을 때만
                    val leftForward = before?.cleanName != dest || directionBeforeMove == 0 ||
                        repo.directionBetween(before, c) == directionBeforeMove
                    if (before != null && before.line == c.line && destinationBetween(before, c, dest) && leftForward) {
                        passedDestination = true
                    } else if ((lastRemaining ?: Int.MAX_VALUE) > remaining) {
                        passedDestination = false
                    }
                    lastRemaining = remaining
                    lastRemainingStation = c
                }
            }

            val wrongWay = !estimated && isWrongDirection(current, plan)

            // 다음 환승 정보
            if (plan.startsWithTransfer) {
                val toSeg = plan.segments.first()
                tStation = current.cleanName
                tLine = toSeg.shortLine
                tBound = toSeg.boundLabel
                tDoor = FastTransferGuide.fastDoor(current.name, current.shortLine, dir, toSeg.shortLine)
                stopsToTransfer = 0
            } else if (plan.segments.size >= 2) {
                val s0 = plan.segments[0]
                val s1 = plan.segments[1]
                tStation = s0.to.cleanName
                tLine = s1.shortLine
                tBound = s1.boundLabel
                tDoor = FastTransferGuide.fastDoor(
                    s0.to.name, s0.shortLine, repo.travelDirection(s0.stations[s0.stations.size - 2], s0.to, 1), s1.shortLine,
                )
                stopsToTransfer = s0.stops
            }

            val holdingTransfer = transferHoldStation == current.cleanName && atCurrent && !plan.isArrived &&
                !plan.startsWithTransfer
            if (holdingTransfer) {
                // 이미 새 노선으로 전환됨 → "지금 이 노선, 이 방향 열차로 갈아타세요"
                tStation = current.cleanName
                tLine = current.shortLine
                tBound = repo.directionLabel(current.line, dir).ifEmpty { null }
                tDoor = null
                stopsToTransfer = 0
            }

            alert = when {
                plan.isArrived && canArrive && !estimated -> DestinationAlertLevel.ARRIVED
                plan.isArrived -> DestinationAlertLevel.APPROACHING
                passedDestination -> DestinationAlertLevel.PASSED
                wrongWay -> DestinationAlertLevel.WRONG_DIRECTION
                plan.startsWithTransfer && atCurrent && !estimated -> DestinationAlertLevel.AT_TRANSFER
                holdingTransfer -> DestinationAlertLevel.AT_TRANSFER
                plan.startsWithTransfer -> DestinationAlertLevel.APPROACHING_TRANSFER
                plan.segments.size == 1 && remaining in 1..alertStopsBefore -> DestinationAlertLevel.APPROACHING
                stopsToTransfer != null && stopsToTransfer in 1..alertStopsBefore -> DestinationAlertLevel.APPROACHING_TRANSFER
                else -> DestinationAlertLevel.NONE
            }
            if (alert == DestinationAlertLevel.ARRIVED || alert == DestinationAlertLevel.APPROACHING) {
                // 마지막 구간이면 환승 안내 숨김
                if (plan.segments.size <= 1 && !plan.startsWithTransfer) {
                    tStation = null; tLine = null; tBound = null; tDoor = null; stopsToTransfer = null
                }
            }

            // 남은 시간 / 도착 예정
            var sec = plan.totalSeconds
            val firstNext = plan.segments.firstOrNull()?.stations?.getOrNull(1)
            if (!plan.startsWithTransfer && next != null && firstNext?.id == next.id) {
                sec -= (progressFrac * SubwayPathFinder.rideSeconds(current, next)).toInt()
            }
            if (!plan.isArrived) {
                remainingMinutes = ((sec + 59) / 60).coerceAtLeast(1)
                eta = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(nowMs + sec * 1000L))
            }

            // 빠른 하차 문: 마지막 구간에서 목적지가 가까울 때
            if (plan.isArrived) {
                if (dir != 0) quick = TripExtras.quickExit(current.id, dir)
            } else if (plan.segments.size == 1 && !plan.startsWithTransfer && remaining <= QUICK_EXIT_STOPS) {
                val st = plan.segments[0].stations
                if (st.size >= 2) quick = TripExtras.quickExit(st.last().id, repo.travelDirection(st[st.size - 2], st.last(), 1))
            }

            // 막차: 이미 타고 가는 구간은 빼고, 갈아탈 곳이나 지금 역에서 막차가 가까우면 안내
            val onBoard = !plan.startsWithTransfer && (estimated || (lastFix?.speedMps ?: 0f) > 2f || prevConfirmed != null)
            LastTrainPlanner.compute(plan, repo, nowMs, onBoard)?.let { info ->
                if (info.minutesLeft <= LAST_TRAIN_NOTE_MIN) {
                    lastNote = info.summary()
                    lastUrgent = info.minutesLeft <= LAST_TRAIN_URGENT_MIN
                }
            }

            // 환승역 도착 → 다음 노선으로 자동 전환 (잠금 호선도 함께)
            if (isNewFix && !estimated && alert == DestinationAlertLevel.AT_TRANSFER && plan.startsWithTransfer) {
                switchLineForTransfer(current, plan)
            }
        }

        val guessed = directionSource == DirectionSource.ROUTE_GUESS && !justSwitched
        justSwitched = false
        val status = buildStatus(
            current, next, alert, remainingStops, remainingMinutes, eta, tStation, tLine, tBound, stopsToTransfer, estimated, dest, atCurrent,
        )

        return SubwayRouteState(
            line = current.line,
            shortLine = current.shortLine,
            lineColorHex = current.colorHex,
            prevStation = prev,
            currentStation = current,
            nextStation = next,
            directionLabel = dirLabel,
            distanceMeters = if (distToCurrent == Double.MAX_VALUE) 0 else distToCurrent.toInt(),
            progressPercent = progress,
            transferLines = repo.transferFamilies(current),
            alertLevel = alert,
            destinationName = dest,
            remainingStops = remainingStops,
            remainingMinutes = remainingMinutes,
            etaText = eta,
            nextTransferStation = tStation,
            nextTransferLine = tLine,
            nextTransferBound = tBound,
            fastTransferDoor = tDoor,
            stopsToTransfer = stopsToTransfer,
            route = plan,
            directionGuessed = guessed,
            isEstimated = estimated,
            isLocked = lockedFamily != null,
            quickExit = quick?.text(),
            quickExitShort = quick?.short(),
            quickExitSpoken = quick?.spoken(),
            lastTrainNote = lastNote,
            lastTrainUrgent = lastUrgent,
            statusMessage = status,
        )
    }

    private fun buildStatus(
        current: Station, next: Station?, alert: DestinationAlertLevel,
        remaining: Int?, minutes: Int?, eta: String?,
        tStation: String?, tLine: String?, tBound: String?, stopsToTransfer: Int?, estimated: Boolean, dest: String?, atCurrent: Boolean,
    ): String {
        val est = if (estimated) " (추정)" else ""
        return when (alert) {
            DestinationAlertLevel.ARRIVED -> "🎯 목적지 ${current.cleanName}역 도착! 내리세요"
            DestinationAlertLevel.APPROACHING ->
                if ((remaining ?: 0) <= 0) "🔔 곧 목적지 ${dest}역 도착$est"
                else "🔔 ${remaining}정거장 후 목적지 ${dest}역$est · 내릴 준비하세요"
            DestinationAlertLevel.AT_TRANSFER ->
                "🔁 ${current.cleanName}에서 ${tLine ?: ""}${tBound?.let { " $it" } ?: ""} 열차로 갈아타세요"
            DestinationAlertLevel.APPROACHING_TRANSFER ->
                if ((stopsToTransfer ?: 0) > 0) "🔁 ${stopsToTransfer}정거장 후 ${tStation ?: ""}에서 ${tLine ?: ""} 환승$est"
                else "🔁 ${tStation ?: ""}에서 ${tLine ?: ""} 환승 준비$est"
            DestinationAlertLevel.PASSED -> "⚠️ 목적지 ${dest}역을 지나쳤어요! 다음 역에서 반대 방향으로"
            DestinationAlertLevel.WRONG_DIRECTION -> "⚠️ 목적지 반대 방향 열차 같아요 (⇄로 방향 수정)"
            DestinationAlertLevel.NONE -> when {
                dest != null && remaining != null ->
                    "🎯 ${dest}까지 ${remaining}역" + (minutes?.let { " · 약 ${it}분" } ?: "") + (eta?.let { " ($it 도착)" } ?: "") + est
                estimated -> "📡 신호 끊김 · 시간 기준 추정 위치"
                next != null && !atCurrent -> "${current.name} → ${next.name}"
                else -> "현재 ${current.name}역"
            }
        }
    }

    private var justSwitched = false

    private fun switchLineForTransfer(current: Station, plan: RoutePlan) {
        justSwitched = true
        val toSeg = plan.segments.first()
        val newStation = toSeg.stations.first()
        transferHoldStation = current.cleanName
        if (lockedFamily != null && lockedFamily != toSeg.shortLine) {
            lockedFamily = toSeg.shortLine
            onLockChanged?.invoke(toSeg.shortLine)
        }
        activeLine = toSeg.line
        confirmed = newStation
        prevConfirmed = null
        direction = repo.directionAlong(toSeg.stations[0], toSeg.stations[1])
        directionSource = if (direction != 0) DirectionSource.ROUTE_GUESS else DirectionSource.NONE
        lastRemaining = null
        lastRemainingStation = null
    }

    /** a → b (같은 노선)로 이동하는 사이에 목적지 역이 있었는지 (a 포함, b 제외) */
    private fun destinationBetween(a: Station, b: Station, dest: String): Boolean {
        if (a.cleanName == dest) return true
        var d = repo.directionBetween(a, b)
        if (d == 0) return false
        var s = a
        repeat(MAX_SKIP_CHECK) {
            val (n, nd) = repo.step(s, d) ?: return false
            if (n.id == b.id) return false
            if (n.cleanName == dest) return true
            s = n
            d = nd
        }
        return false
    }

    /**
     * 사용자가 추천과 다른 길로 가는 중일 때(예: 주안에서 환승 안 하고 석남까지 계속 감)
     * '반대 방향'이라고 잘못 경고하지 않도록, 지금 방향으로 계속 가는 경로가
     * 추천 경로보다 [FOLLOW_TOLERANCE_SEC] 이내로만 느리면 그 경로를 씁니다.
     * 환승하라는 안내(환승역에 서 있음)는 건드리지 않습니다.
     */
    private fun followCurrentDirection(current: Station, next: Station, dest: String, best: RoutePlan): RoutePlan? {
        if (best.isArrived || best.startsWithTransfer) return null
        if (direction == 0 || directionSource == DirectionSource.ROUTE_GUESS || directionSource == DirectionSource.NONE) return null
        val first = best.segments.firstOrNull() ?: return null
        if (first.line != current.line) return null
        val routeDir = repo.directionAlong(first.stations[0], first.stations[1])
        if (routeDir == 0 || routeDir == direction) return null // 이미 지금 방향이 추천 경로
        val fromNext = planTo(next, dest) ?: return null
        val fs = fromNext.segments.firstOrNull()
        // 다음 역에서 다시 되돌아오는 경로면 의미 없음
        if (fs != null && fs.line == current.line && fs.stations.getOrNull(1)?.id == current.id) return null
        // 1호선 공용 구간처럼 노선 항목만 바뀌는 애매한 경우는 손대지 않음
        if (fs != null && fs.line != current.line && !fromNext.startsWithTransfer) return null
        val legSec = SubwayPathFinder.rideSeconds(current, next)
        if (fromNext.totalSeconds + legSec > best.totalSeconds + FOLLOW_TOLERANCE_SEC) return null

        val leg = RouteSegment(
            line = current.line,
            shortLine = current.shortLine,
            colorHex = current.colorHex,
            stations = listOf(current, next),
            boundLabel = repo.directionLabel(current.line, direction),
            seconds = legSec,
        )
        val segments = if (fs != null && fs.line == current.line && !fromNext.startsWithTransfer) {
            listOf(fs.copy(stations = listOf(current) + fs.stations, seconds = fs.seconds + legSec)) + fromNext.segments.drop(1)
        } else {
            listOf(leg) + fromNext.segments
        }
        return RoutePlan(current, segments, fromNext.totalSeconds + legSec, startsWithTransfer = false)
    }

    private fun isWrongDirection(current: Station, plan: RoutePlan): Boolean {
        if (directionSource != DirectionSource.STATIONS || direction == 0) return false
        if (plan.startsWithTransfer) return false
        val seg = plan.segments.firstOrNull() ?: return false
        if (seg.line != current.line) return false
        val routeDir = repo.directionAlong(seg.stations[0], seg.stations[1])
        if (routeDir == 0 || routeDir == direction) return false
        if (repo.isCircular(current.line)) {
            // 순환선은 반대로 돌아도 크게 손해가 아니면 경고하지 않음
            val size = repo.lineStations(current.line).size
            val other = size - seg.stops
            if (other - seg.stops <= 4) return false
        }
        return true
    }

    private fun guessDirectionFromRoute(current: Station) {
        val dest = destinationName ?: return
        val p = planTo(current, dest) ?: return
        if (p.startsWithTransfer) return
        val seg = p.segments.firstOrNull() ?: return
        if (seg.line != current.line) return
        val d = repo.directionAlong(seg.stations[0], seg.stations[1])
        if (d != 0) {
            direction = d
            directionSource = DirectionSource.ROUTE_GUESS
        }
    }

    /** 마지막으로 역이 바뀌기 직전의 진행 방향 */
    private var directionBeforeMove = 0
    /** 한 번 확인된 새 역 (두 번째 확인을 기다리는 중) */
    private var pendingStationId: String? = null
    /** 지금 확정역을 확정한 시각 */
    private var confirmedAtMs = 0L
    /** 위치 튐으로 보고 방향을 지킨 적이 있음 (연달아 두 번은 안 지킴) */
    private var reversalGuarded = false

    private fun updateConfirmed(st: Station, nowMs: Long) {
        val old = confirmed
        pendingStationId = null
        if (old?.id != st.id) directionBeforeMove = direction
        if (old == null) {
            confirmed = st
            confirmedAtMs = nowMs
            activeLine = st.line
            return
        }
        if (old.id == st.id) return
        if (transferHoldStation != null && st.cleanName != transferHoldStation) transferHoldStation = null
        val justConfirmed = nowMs - confirmedAtMs < REVERSAL_MIN_MS
        confirmedAtMs = nowMs
        if (old.line == st.line) {
            val d = repo.directionBetween(old, st)
            if (d != 0 && d == -direction && directionSource == DirectionSource.STATIONS && justConfirmed &&
                !reversalGuarded && !repo.isCircular(st.line)
            ) {
                // 방금 앞 역으로 확정됐다가 곧바로 뒤로 돌아옴 → 열차가 거꾸로 간 게 아니라 위치가 튄 것.
                // 진행 방향은 그대로 두고 역만 바로잡음 (한 번 더 뒤로 가면 그땐 진짜 방향 전환으로 봄)
                reversalGuarded = true
                prevConfirmed = null
            } else if (d != 0) {
                if (d == direction) reversalGuarded = false
                direction = d
                directionSource = DirectionSource.STATIONS
                prevConfirmed = old
            }
        } else {
            // 노선 항목이 바뀜
            // ① 같은 열차로 이어지는 곳(6호선 응암↔응암순환)이면 그대로 진행 방향 계산
            val through = repo.travelDirection(old, st)
            // ② 같은 이름 역이 새 노선에 있으면 그 역 기준으로 방향 계산 (1호선 공용 구간 등)
            val counterpart = repo.lineStations(st.line).firstOrNull { it.cleanName == old.cleanName }
            val d = if (counterpart != null && counterpart.id != st.id) repo.directionBetween(counterpart, st) else 0
            if (through != 0) {
                direction = through
                directionSource = DirectionSource.STATIONS
                prevConfirmed = old
            } else if (d != 0) {
                direction = d
                directionSource = DirectionSource.STATIONS
                prevConfirmed = counterpart
            } else if (!(directionSource == DirectionSource.ROUTE_GUESS && activeLine == st.line)) {
                resetDirection()
                prevConfirmed = null
            }
        }
        confirmed = st
        activeLine = st.line
    }

    private fun nearestOnLine(fix: Fix, line: String): Pair<Station, Double>? =
        repo.lineStations(line)
            .map { it to StationRepository.haversineMeters(fix.lat, fix.lng, it.lat, it.lng) }
            .minByOrNull { it.second }

    /**
     * 이 위치로 [st] 역에 '도착/통과'했다고 확정해도 되는지.
     * - 역 간격에 맞춘 반경(150~400m) 안이어야 하고, 위치 정확도가 나쁘면 그만큼 더 가까워야 함
     * - 옆 역과 헷갈릴 만한 위치(역 사이 중간쯤)면 보류
     * 지하에서 위치가 앞 역 쪽으로 수백 m 튀어 '도착! 내리세요'가 한 정거장 일찍 뜨던 문제 방지
     */
    private fun canConfirm(fix: Fix, st: Station, dist: Double): Boolean {
        val acc = (fix.accuracyM ?: DEFAULT_ACCURACY_M).toDouble()
        val around = listOfNotNull(repo.neighbor(st, 1), repo.neighbor(st, -1))
        val spacing = around.minOfOrNull { StationRepository.distance(st, it) } ?: LONE_SPACING_M
        val radius = (spacing * 0.45).coerceIn(MIN_CONFIRM_RADIUS_M, ARRIVAL_RADIUS_M)
        if (dist + acc * 0.5 > radius) return false
        if (acc > spacing * 0.6) return false
        val other = around.minOfOrNull { StationRepository.haversineMeters(fix.lat, fix.lng, it.lat, it.lng) } ?: return true
        return dist <= other * 0.6
    }

    /** 확정역 → 다음 역 선분에서 [SEGMENT_CORRIDOR_M] 안쪽을 움직이는 중인지 */
    private fun onActiveSegment(fix: Fix): Boolean {
        val c = confirmed ?: return false
        if (direction == 0) return false
        if ((fix.speedMps ?: 0f) < 3f) return false
        if (lockedFamily != null && c.shortLine != lockedFamily) return false
        val n = repo.neighbor(c, direction) ?: return false
        if (StationRepository.haversineMeters(fix.lat, fix.lng, c.lat, c.lng) <= ARRIVAL_RADIUS_M) return false
        if (StationRepository.haversineMeters(fix.lat, fix.lng, n.lat, n.lng) <= ARRIVAL_RADIUS_M) return false
        return distanceToSegmentM(fix, c, n) <= SEGMENT_CORRIDOR_M
    }

    private fun distanceToSegmentM(fix: Fix, a: Station, b: Station): Double {
        val k = cos(Math.toRadians(a.lat))
        val bx = (b.lng - a.lng) * k
        val by = b.lat - a.lat
        val px = (fix.lng - a.lng) * k
        val py = fix.lat - a.lat
        val len2 = bx * bx + by * by
        val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        val dx = px - t * bx
        val dy = py - t * by
        return sqrt(dx * dx + dy * dy) * METERS_PER_DEGREE
    }

    private fun selectBest(cands: List<Pair<Station, Double>>): Pair<Station, Double> {
        val active = activeLine
        if (active != null) {
            // 같은 계열이 겹치는 역(2호선 성수, 5호선 강동 등)에서는 지금 타고 있는 노선 항목을 먼저
            cands.firstOrNull { it.first.line == active && it.second <= CORRIDOR_M }?.let { return it }
            cands.firstOrNull { it.first.shortLine == active && it.second <= CORRIDOR_M }?.let { return it }
        }
        return cands.first()
    }

    private fun inferFromBearing(current: Station, bearing: Double): Int {
        fun diffTo(s: Station?): Double = s?.let {
            StationRepository.angleDiffDegrees(
                bearing, StationRepository.bearingDegrees(current.lat, current.lng, it.lat, it.lng),
            )
        } ?: 999.0
        val up = diffTo(repo.neighbor(current, 1))
        val down = diffTo(repo.neighbor(current, -1))
        return when {
            up < 45 && up < down -> 1
            down < 45 && down < up -> -1
            else -> 0
        }
    }

    /** 투영 진행률 (자르지 않음: 음수면 아직 현재역 앞) */
    private fun projectRaw(fix: Fix, a: Station, b: Station): Double {
        val k = cos(Math.toRadians(a.lat))
        val bx = (b.lng - a.lng) * k
        val by = b.lat - a.lat
        val px = (fix.lng - a.lng) * k
        val py = fix.lat - a.lat
        val len2 = bx * bx + by * by
        if (len2 <= 0.0) return 0.0
        return (px * bx + py * by) / len2
    }

    // ───────────────────────── 미리보기 ─────────────────────────

    /** 팝업을 좌우로 밀었을 때 앞/뒤 역 미리보기 */
    fun previewState(base: SubwayRouteState, offset: Int): SubwayRouteState {
        if (offset == 0) return base
        val cur = base.currentStation ?: return base
        val dir = if (direction == 0) 1 else direction
        val target = stationAtOffset(cur, dir, offset)
        val before = stationAtOffset(cur, dir, offset - 1).takeIf { it.id != target.id }
        val after = stationAtOffset(cur, dir, offset + 1).takeIf { it.id != target.id }
        val dest = destinationName
        val fromHere = dest?.let { planTo(target, it) }
        val sign = if (offset > 0) "+" else ""
        val extra = fromHere?.let { p ->
            if (p.isArrived) " · 목적지" else " · 여기서 ${dest}까지 ${p.totalStops}역"
        } ?: ""
        return base.copy(
            prevStation = before,
            currentStation = target,
            nextStation = after,
            progressPercent = 0,
            isPreviewMode = true,
            transferLines = repo.transferFamilies(target),
            alertLevel = DestinationAlertLevel.NONE,
            statusMessage = "👀 미리보기 ($sign${offset}역)$extra · 탭하면 복귀",
        )
    }

    private fun stationAtOffset(cur: Station, dir: Int, offset: Int): Station {
        if (offset == 0) return cur
        val list = repo.lineStations(cur.line)
        val idx = list.indexOfFirst { it.id == cur.id }
        if (idx < 0) return cur
        val target = idx + dir * offset
        return if (repo.isCircular(cur.line)) list[((target % list.size) + list.size) % list.size]
        else list[target.coerceIn(0, list.size - 1)]
    }

    private fun resetDirection() {
        direction = 0
        directionSource = DirectionSource.NONE
    }

    private fun resetDestinationTracking() {
        pendingStationId = null
        lastRemaining = null
        lastRemainingStation = null
        passedDestination = false
        transferHoldStation = null
    }

    companion object {
        const val AUTO = "AUTO"
        /** 이 거리 안이면 그 역에 '도착/통과'로 확정 */
        const val ARRIVAL_RADIUS_M = 400.0
        /** 이 거리 안이면 정차 중으로 보고 진행률 0 */
        const val AT_STATION_M = 120.0
        /** 진행 중인 노선을 우선 유지하는 반경 */
        const val CORRIDOR_M = 600.0
        /** 역과 역 사이를 달리는 중으로 보는 선분 폭 */
        const val SEGMENT_CORRIDOR_M = 350.0
        private const val METERS_PER_DEGREE = 111_320.0
        /** 고정 호선에서 이만큼 멀어지면 자동 해제 후보 */
        const val UNLOCK_FAR_M = 900.0
        const val OUT_OF_RANGE_M = 3000.0
        /** 역 확정 반경의 최소값 (역 간격이 좁은 곳) */
        const val MIN_CONFIRM_RADIUS_M = 150.0
        /** 정확도 정보가 없는 위치는 이 정도로 봄 */
        private const val DEFAULT_ACCURACY_M = 30f
        /** 옆 역이 없을 때(종점 1개짜리 등) 역 간격 대신 쓰는 값 */
        private const val LONE_SPACING_M = 1500.0
        /** 이보다 빠르면 아직 달리는 중이라 '도착! 내리세요'를 미룸 (약 22km/h) */
        const val ARRIVE_MAX_SPEED_MPS = 6f
        /** 역 확정 후 이 시간 안에 바로 뒤 역으로 돌아오면 위치 튐으로 봄 (열차가 이렇게 빨리 되돌아갈 수 없음) */
        const val REVERSAL_MIN_MS = 90_000L
        /** 이 시간 동안 위치가 없으면 신호 약함 */
        const val STALE_MS = 25_000L
        /** 신호 없이 추정하는 최대 시간 / 역 수 */
        const val MAX_ESTIMATE_MS = 12 * 60_000L
        const val MAX_ESTIMATE_STATIONS = 3
        /** 목적지 몇 정거장 전부터 빠른 하차 문을 보여줄지 */
        const val QUICK_EXIT_STOPS = 3
        /** 막차까지 이 분 안이면 안내 / 서두름 */
        const val LAST_TRAIN_NOTE_MIN = 60
        const val LAST_TRAIN_URGENT_MIN = 15
        /** 움직임 센서가 있을 때는 더 오래·멀리 셈 */
        const val MAX_MOTION_ESTIMATE_MS = 30 * 60_000L
        const val MAX_MOTION_STATIONS = 15
        const val MOTION_ALIVE_MS = 15_000L
        const val FAST_FACTOR = 0.6
        /** 역을 떠나 역간 주행 시간의 이만큼도 안 돼서 서면 터널 안 정차로 봄 */
        const val MIN_EDGE_FRACTION = 0.5
        const val SLOW_FACTOR = 2.5
        private const val MAX_MOTION_EVENTS = 64
        private const val MAX_SKIP_CHECK = 8
        /** 지금 방향으로 계속 가는 길이 이만큼까지 느려도 그 길로 안내 (10분) */
        const val FOLLOW_TOLERANCE_SEC = 600
    }
}
