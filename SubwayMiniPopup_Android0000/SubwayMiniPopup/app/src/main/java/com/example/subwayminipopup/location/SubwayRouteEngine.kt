package com.example.subwayminipopup.location

import com.example.subwayminipopup.data.DestinationAlertLevel
import com.example.subwayminipopup.data.Fix
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt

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

        val (best, bestDist) = selectBest(candidates)
        if (bestDist > OUT_OF_RANGE_M) {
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

        val accuracyOk = fix.accuracyM == null || fix.accuracyM <= MAX_CONFIRM_ACCURACY_M
        if (isNewFix && bestDist <= ARRIVAL_RADIUS_M && accuracyOk) updateConfirmed(best)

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
        if (direction == 0) guessDirectionFromRoute(current)

        val next = if (direction != 0) repo.neighbor(current, direction) else null
        val prev = prevConfirmed?.takeIf { it.line == current.line && it.id != current.id }
            ?: if (direction != 0) repo.neighbor(current, -direction) else null

        val distToCurrent = StationRepository.haversineMeters(fix.lat, fix.lng, current.lat, current.lng)
        val frac = if (next != null && distToCurrent > AT_STATION_M) projectFraction(fix, current, next) else 0.0
        if (isNewFix) lastProgressFrac = frac

        val st = buildState(
            current = current, prev = prev, next = next, progressFrac = frac,
            distToCurrent = distToCurrent, nowMs = nowMs, isNewFix = isNewFix, estimated = false,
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
        if (cur == null || direction == 0 || base.isOutOfRange || ageMs > MAX_ESTIMATE_MS) {
            val where = base.currentStation?.let { s ->
                base.nextStation?.let { "${s.name} → ${it.name}" } ?: "${s.name}역 기준"
            } ?: "위치"
            return base.copy(isSignalWeak = true, statusMessage = "📡 지하 구간(신호 약함) · $where 유지 중")
        }
        // 마지막 실제 위치에서 경과 시간만큼 열차가 진행했다고 가정
        var secs = ageMs / 1000.0
        var c: Station = cur
        var n: Station? = repo.neighbor(c, direction)
        var t = lastProgressFrac
        var passed = 0
        while (n != null) {
            val edge = SubwayPathFinder.rideSeconds(c, n).toDouble()
            val left = (1.0 - t) * edge
            if (secs < left || passed >= MAX_ESTIMATE_STATIONS) {
                t = (t + secs / edge).coerceAtMost(0.95)
                break
            }
            secs -= left
            c = n
            n = repo.neighbor(c, direction)
            t = 0.0
            passed++
        }
        val prev = repo.neighbor(c, -direction)
        val st = buildState(
            current = c, prev = prev, next = n, progressFrac = t,
            distToCurrent = if (t <= 0.0) 0.0 else Double.MAX_VALUE,
            nowMs = nowMs, isNewFix = false, estimated = passed > 0,
        )
        val msg = if (st.alertLevel == DestinationAlertLevel.NONE && passed == 0) "📡 신호 약함 · ${st.statusMessage}" else st.statusMessage
        return st.copy(isSignalWeak = true, statusMessage = msg)
    }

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
    ): SubwayRouteState {
        val atCurrent = distToCurrent <= ARRIVAL_RADIUS_M
        val progress = (progressFrac * 100).roundToInt().coerceIn(0, 99)
        val dirLabel = repo.directionLabel(current.line, direction).let {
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

        val dest = destinationName
        if (dest != null) {
            plan = pathFinder.plan(current, dest)
        }
        if (dest != null && plan != null) {
            val remaining = plan.totalStops
            remainingStops = remaining

            // 확정역이 바뀔 때: 그 사이에 목적지가 있었으면 '지나침', 다시 가까워지면 해제
            if (isNewFix && !estimated) {
                val c = confirmed
                val before = lastRemainingStation
                if (c != null && c.id != before?.id) {
                    if (before != null && before.line == c.line && destinationBetween(before, c, dest)) {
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
                tDoor = FastTransferGuide.fastDoor(current.name, current.shortLine, direction, toSeg.shortLine)
                stopsToTransfer = 0
            } else if (plan.segments.size >= 2) {
                val s0 = plan.segments[0]
                val s1 = plan.segments[1]
                tStation = s0.to.cleanName
                tLine = s1.shortLine
                tBound = s1.boundLabel
                tDoor = FastTransferGuide.fastDoor(
                    s0.to.name, s0.shortLine, repo.directionBetween(s0.stations[0], s0.stations[1]), s1.shortLine,
                )
                stopsToTransfer = s0.stops
            }

            val holdingTransfer = transferHoldStation == current.cleanName && atCurrent && !plan.isArrived &&
                !plan.startsWithTransfer
            if (holdingTransfer) {
                // 이미 새 노선으로 전환됨 → "지금 이 노선, 이 방향 열차로 갈아타세요"
                tStation = current.cleanName
                tLine = current.shortLine
                tBound = repo.directionLabel(current.line, direction).ifEmpty { null }
                tDoor = null
                stopsToTransfer = 0
            }

            alert = when {
                plan.isArrived && atCurrent && !estimated -> DestinationAlertLevel.ARRIVED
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
        direction = repo.directionBetween(toSeg.stations[0], toSeg.stations[1])
        directionSource = if (direction != 0) DirectionSource.ROUTE_GUESS else DirectionSource.NONE
        lastRemaining = null
        lastRemainingStation = null
    }

    /** a → b (같은 노선)로 이동하는 사이에 목적지 역이 있었는지 (a 포함, b 제외) */
    private fun destinationBetween(a: Station, b: Station, dest: String): Boolean {
        if (a.cleanName == dest) return true
        val d = repo.directionBetween(a, b)
        if (d == 0) return false
        var s = a
        repeat(MAX_SKIP_CHECK) {
            val n = repo.neighbor(s, d) ?: return false
            if (n.id == b.id) return false
            if (n.cleanName == dest) return true
            s = n
        }
        return false
    }

    private fun isWrongDirection(current: Station, plan: RoutePlan): Boolean {
        if (directionSource != DirectionSource.STATIONS || direction == 0) return false
        if (plan.startsWithTransfer) return false
        val seg = plan.segments.firstOrNull() ?: return false
        if (seg.line != current.line) return false
        val routeDir = repo.directionBetween(seg.stations[0], seg.stations[1])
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
        val p = pathFinder.plan(current, dest) ?: return
        if (p.startsWithTransfer) return
        val seg = p.segments.firstOrNull() ?: return
        if (seg.line != current.line) return
        val d = repo.directionBetween(seg.stations[0], seg.stations[1])
        if (d != 0) {
            direction = d
            directionSource = DirectionSource.ROUTE_GUESS
        }
    }

    private fun updateConfirmed(st: Station) {
        val old = confirmed
        if (old == null) {
            confirmed = st
            activeLine = st.line
            return
        }
        if (old.id == st.id) return
        if (transferHoldStation != null && st.cleanName != transferHoldStation) transferHoldStation = null
        if (old.line == st.line) {
            val d = repo.directionBetween(old, st)
            if (d != 0) {
                direction = d
                directionSource = DirectionSource.STATIONS
                prevConfirmed = old
            }
        } else {
            // 노선이 바뀜: 같은 이름 역이 새 노선에 있으면 그 역 기준으로 방향 계산 (1호선 공용 구간 등)
            val counterpart = repo.lineStations(st.line).firstOrNull { it.cleanName == old.cleanName }
            val d = if (counterpart != null && counterpart.id != st.id) repo.directionBetween(counterpart, st) else 0
            if (d != 0) {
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

    private fun selectBest(cands: List<Pair<Station, Double>>): Pair<Station, Double> {
        val active = activeLine
        if (active != null) {
            cands.firstOrNull { (it.first.line == active || it.first.shortLine == active) && it.second <= CORRIDOR_M }
                ?.let { return it }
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

    /** 현재역→다음역 선분 위로 위치를 투영한 진행률 (0~1) */
    private fun projectFraction(fix: Fix, a: Station, b: Station): Double {
        val k = cos(Math.toRadians(a.lat))
        val bx = (b.lng - a.lng) * k
        val by = b.lat - a.lat
        val px = (fix.lng - a.lng) * k
        val py = fix.lat - a.lat
        val len2 = bx * bx + by * by
        if (len2 <= 0.0) return 0.0
        return ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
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
        val fromHere = dest?.let { pathFinder.plan(target, it) }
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
        /** 고정 호선에서 이만큼 멀어지면 자동 해제 후보 */
        const val UNLOCK_FAR_M = 900.0
        const val OUT_OF_RANGE_M = 3000.0
        /** 이보다 부정확한 위치로는 역을 확정하지 않음 */
        const val MAX_CONFIRM_ACCURACY_M = 800f
        /** 이 시간 동안 위치가 없으면 신호 약함 */
        const val STALE_MS = 25_000L
        /** 신호 없이 추정하는 최대 시간 / 역 수 */
        const val MAX_ESTIMATE_MS = 12 * 60_000L
        const val MAX_ESTIMATE_STATIONS = 3
        private const val MAX_SKIP_CHECK = 8
    }
}
