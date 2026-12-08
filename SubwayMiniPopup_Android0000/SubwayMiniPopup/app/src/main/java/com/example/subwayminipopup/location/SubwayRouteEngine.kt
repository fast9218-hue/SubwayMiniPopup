package com.example.subwayminipopup.location

import android.location.Location
import com.example.subwayminipopup.data.DestinationAlertLevel
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState

class SubwayRouteEngine(private val repository: StationRepository) {

    private val pathFinder = SubwayPathFinder(repository)

    var lockedLine: String? = null
        private set

    var destinationStationName: String? = null

    private var activeLine: String? = null
    private var lastConfirmedStation: Station? = null
    private var prevConfirmedStation: Station? = null
    private var travelDirectionSign: Int = 0
    private var lastFixTimeMs: Long = 0L
    private var lastLocation: Location? = null

    companion object {
        private const val ARRIVAL_RADIUS_M = 420.0
        private const val CORRIDOR_RADIUS_M = 3000.0
        private const val SIGNAL_STALE_MS = 25_000L
    }

    fun reset() {
        activeLine = null
        lastConfirmedStation = null
        prevConfirmedStation = null
        travelDirectionSign = 0
        lastFixTimeMs = 0L
    }

    fun setLockedLine(line: String?): SubwayRouteState? {
        val normalized = line?.takeIf { it.isNotBlank() && it != "AUTO" }
        if (lockedLine != normalized) {
            lockedLine = normalized
            activeLine = normalized
            lastConfirmedStation = null
            prevConfirmedStation = null
            travelDirectionSign = 0
        }
        return lastLocation?.let { onLocationUpdate(it) }
    }

    fun recomputeLastState(): SubwayRouteState? = lastLocation?.let { onLocationUpdate(it) }

    fun reverseDirection(): SubwayRouteState? {
        travelDirectionSign = when (travelDirectionSign) {
            1 -> -1
            -1 -> 1
            else -> 1
        }
        prevConfirmedStation = null
        return lastLocation?.let { onLocationUpdate(it) }
    }

    fun onLocationUpdate(location: Location): SubwayRouteState {
        lastLocation = location
        lastFixTimeMs = System.currentTimeMillis()

        val allCandidates = repository.findNearestStations(
            lat = location.latitude,
            lng = location.longitude,
            lineFilter = null,
            limit = 10
        )
        val nearestList = if (lockedLine != null) {
            val lockedCandidates = repository.findNearestStations(
                lat = location.latitude,
                lng = location.longitude,
                lineFilter = lockedLine,
                limit = 4
            )
            val bestLockedDist = lockedCandidates.firstOrNull()?.second ?: Double.MAX_VALUE
            val bestAny = allCandidates.firstOrNull()
            if (bestLockedDist > 900.0 && bestAny != null && bestAny.second <= ARRIVAL_RADIUS_M &&
                bestAny.first.line != lockedLine && bestAny.first.shortLine != lockedLine
            ) {
                lockedLine = null
                activeLine = bestAny.first.line
                prevConfirmedStation = null
                travelDirectionSign = 0
                allCandidates
            } else {
                lockedCandidates
            }
        } else {
            allCandidates
        }

        if (nearestList.isEmpty()) {
            return SubwayRouteState(statusMessage = "역 데이터를 불러오지 못했습니다.")
        }

        val matchedPair = selectBestStation(nearestList)
        val nearest = matchedPair.first
        val distanceM = matchedPair.second.toInt()

        if (distanceM > CORRIDOR_RADIUS_M) {
            val kmStr = String.format("%.1fkm", distanceM / 1000.0)
            return SubwayRouteState(
                line = nearest.line,
                shortLine = nearest.shortLine,
                lineColorHex = nearest.colorHex,
                currentStation = null,
                distanceMeters = distanceM,
                directionLabel = "역 반경 밖",
                statusMessage = "가까운 역: ${nearest.name} ($kmStr)"
            )
        }

        if (distanceM <= ARRIVAL_RADIUS_M) {
            updateConfirmedStation(nearest)
        }

        val current = lastConfirmedStation ?: nearest
        val lineStations = repository.getStationsByLine(current.line)
        if (travelDirectionSign == 0 && location.hasBearing() && location.speed > 3.0f) {
            travelDirectionSign = inferDirectionFromBearing(current, lineStations, location.bearing.toDouble())
        }

        val isLoopLine = current.line == "2호선"
        val currentIdx = lineStations.indexOfFirst { it.id == current.id }

        val prevStation = when {
            prevConfirmedStation != null && prevConfirmedStation?.line == current.line -> prevConfirmedStation
            travelDirectionSign == 1 && currentIdx > 0 -> lineStations[currentIdx - 1]
            travelDirectionSign == 1 && isLoopLine && lineStations.isNotEmpty() -> lineStations.last()
            travelDirectionSign == -1 && currentIdx in 0 until lineStations.lastIndex -> lineStations[currentIdx + 1]
            travelDirectionSign == -1 && isLoopLine && lineStations.isNotEmpty() -> lineStations.first()
            else -> null
        }

        val nextStation = when {
            travelDirectionSign == 1 && currentIdx in 0 until lineStations.lastIndex -> lineStations[currentIdx + 1]
            travelDirectionSign == 1 && isLoopLine && lineStations.isNotEmpty() -> lineStations.first()
            travelDirectionSign == -1 && currentIdx > 0 -> lineStations[currentIdx - 1]
            travelDirectionSign == -1 && isLoopLine && lineStations.isNotEmpty() -> lineStations.last()
            else -> null
        }

        val terminalName = when {
            isLoopLine && travelDirectionSign == 1 -> "외선순환"
            isLoopLine && travelDirectionSign == -1 -> "내선순환"
            travelDirectionSign == 1 -> lineStations.lastOrNull()?.name?.let { "$it 방면" } ?: "하행"
            travelDirectionSign == -1 -> lineStations.firstOrNull()?.name?.let { "$it 방면" } ?: "상행"
            else -> "방면 탐색 중 (⇄로 전환)"
        }

        val progress = calculateProgress(location, current, nextStation)
        val transfers = repository.getTransferLines(current.name, current.shortLine)

        // 목적지 및 환승 경로 계산
        val destName = destinationStationName
        val guidance = if (!destName.isNullOrBlank()) pathFinder.findGuidance(current, destName) else null
        val destClean = destName?.let { StationRepository.cleanName(it) }
        val curClean = StationRepository.cleanName(current.name)
        val nextClean = nextStation?.let { StationRepository.cleanName(it.name) }

        val transferStationClean = guidance?.nextTransferStation
        val transferTargetLine = guidance?.nextTransferToLine
        val transferBound = guidance?.nextTransferBound
        val fastDoor = if (transferStationClean != null && transferTargetLine != null) {
            FastTransferGuide.getFastDoor(transferStationClean, current.shortLine, travelDirectionSign, transferTargetLine)
        } else null

        val alertLevel = when {
            destClean.isNullOrBlank() -> DestinationAlertLevel.NONE
            curClean == destClean && distanceM <= ARRIVAL_RADIUS_M ->
                DestinationAlertLevel.ARRIVED
            nextClean != null && nextClean == destClean ->
                DestinationAlertLevel.ONE_STOP_BEFORE
            transferStationClean != null && curClean == transferStationClean && distanceM <= ARRIVAL_RADIUS_M ->
                DestinationAlertLevel.ARRIVED_TRANSFER
            transferStationClean != null && nextClean != null && nextClean == transferStationClean ->
                DestinationAlertLevel.ONE_STOP_BEFORE_TRANSFER
            else -> DestinationAlertLevel.NONE
        }

        val inTransit = distanceM > ARRIVAL_RADIUS_M
        val stopsLabel = guidance?.let { g ->
            val mins = g.estimatedMinutes
            val etaCal = java.util.Calendar.getInstance().apply { add(java.util.Calendar.MINUTE, mins) }
            val etaStr = String.format("%02d:%02d", etaCal.get(java.util.Calendar.HOUR_OF_DAY), etaCal.get(java.util.Calendar.MINUTE))
            "${g.remainingStops}역(약${mins}분·${etaStr}도착)"
        }
        val boundText = if (!transferBound.isNullOrBlank()) " $transferBound" else ""
        val doorText = if (!fastDoor.isNullOrBlank()) " · 🚪${fastDoor}칸" else ""

        val transferHint = if (transferStationClean != null && transferTargetLine != null) {
            "환승: ${transferStationClean}(${transferTargetLine}$boundText)$doorText"
        } else if (transfers.isNotEmpty()) {
            "환승 ${transfers.joinToString(",")}"
        } else null

        val statusMsg = when (alertLevel) {
            DestinationAlertLevel.ARRIVED ->
                "🎯 목적지 ${current.name}역 도착! 하차하세요"
            DestinationAlertLevel.ONE_STOP_BEFORE ->
                "🔔 다음 역이 목적지 ${nextStation?.name}역입니다!"
            DestinationAlertLevel.ARRIVED_TRANSFER ->
                "🔄 ${current.name} 도착! ${transferTargetLine ?: ""}$boundText 환승$doorText"
            DestinationAlertLevel.ONE_STOP_BEFORE_TRANSFER ->
                "🔔 다음 역 ${nextStation?.name} 환승! ${transferTargetLine ?: ""}$boundText$doorText"
            DestinationAlertLevel.NONE -> {
                val parts = buildList {
                    if (stopsLabel != null) add("🎯 $stopsLabel")
                    if (transferHint != null) add(transferHint)
                    if (isEmpty()) {
                        if (nextStation != null && inTransit) add("${current.name} → ${nextStation.name} (${progress}%)")
                        else if (nextStation != null) add("${current.name}역 · 다음 ${nextStation.name}")
                        else add("현재 ${current.name}역 (${distanceM}m)")
                    }
                }
                parts.joinToString(" · ")
            }
        }

        return SubwayRouteState(
            line = current.line,
            shortLine = current.shortLine,
            lineColorHex = current.colorHex,
            prevStation = prevStation,
            currentStation = current,
            nextStation = nextStation,
            directionLabel = terminalName,
            distanceMeters = distanceM,
            progressPercent = progress,
            transferLines = transfers,
            alertLevel = alertLevel,
            nextTransferStationName = transferStationClean,
            nextTransferTargetLine = transferTargetLine,
            nextTransferBound = transferBound,
            fastTransferDoor = fastDoor,
            remainingStopsToGoal = guidance?.remainingStops,
            isInTransit = inTransit,
            isSignalWeak = false,
            isPreviewMode = false,
            statusMessage = statusMsg
        )
    }

    private fun calculateProgress(location: Location, current: Station, next: Station?): Int {
        if (next == null) return 0
        val totalDist = StationRepository.haversineMeters(current.lat, current.lng, next.lat, next.lng)
        if (totalDist < 50.0) return 0
        val distFromCur = StationRepository.haversineMeters(current.lat, current.lng, location.latitude, location.longitude)
        return ((distFromCur / totalDist) * 100.0).toInt().coerceIn(5, 98)
    }

    fun getPreviewState(baseState: SubwayRouteState, offset: Int): SubwayRouteState {
        if (offset == 0) return baseState
        val cur = baseState.currentStation ?: return baseState
        val lineStations = repository.getStationsByLine(cur.line)
        if (lineStations.isEmpty()) return baseState

        val curIdx = lineStations.indexOfFirst { it.id == cur.id }
        if (curIdx == -1) return baseState

        val dir = if (travelDirectionSign != 0) travelDirectionSign else 1
        val isLoop = cur.line == "2호선"
        val size = lineStations.size

        fun stationAt(index: Int): Station? {
            return if (isLoop) {
                lineStations[((index % size) + size) % size]
            } else if (index in 0 until size) {
                lineStations[index]
            } else {
                null
            }
        }

        val targetIdx = if (isLoop) {
            (((curIdx + offset * dir) % size) + size) % size
        } else {
            (curIdx + offset * dir).coerceIn(0, size - 1)
        }

        val previewCur = lineStations[targetIdx]
        val previewPrev = stationAt(targetIdx - dir)
        val previewNext = stationAt(targetIdx + dir)
        val stepLabel = if (offset > 0) "+${offset}역" else "${offset}역"

        return baseState.copy(
            prevStation = previewPrev,
            currentStation = previewCur,
            nextStation = previewNext,
            isPreviewMode = true,
            statusMessage = "👀 미리보기 ($stepLabel) · 10초 후 현위치 복귀"
        )
    }

    fun markSignalWeakIfStale(currentState: SubwayRouteState): SubwayRouteState {
        if (lastFixTimeMs == 0L) return currentState
        val elapsed = System.currentTimeMillis() - lastFixTimeMs
        if (elapsed < SIGNAL_STALE_MS) return currentState
        val cur = currentState.currentStation ?: return currentState
        val next = currentState.nextStation
        val msg = if (next != null) {
            "지하 구간(신호 약함) · ${cur.name} → ${next.name} 유지 중"
        } else {
            "지하 구간(신호 약함) · ${cur.name}역 기준 대기 중"
        }
        return currentState.copy(isSignalWeak = true, statusMessage = msg)
    }

    private fun selectBestStation(candidates: List<Pair<Station, Double>>): Pair<Station, Double> {
        val currentActive = lockedLine ?: activeLine ?: return candidates.first()
        val sameLineCandidate = candidates.firstOrNull {
            (it.first.line == currentActive || it.first.shortLine == currentActive) &&
                it.second <= ARRIVAL_RADIUS_M * 1.4
        }
        return sameLineCandidate ?: candidates.first()
    }

    private fun updateConfirmedStation(newStation: Station) {
        val prev = lastConfirmedStation
        if (prev == null) {
            activeLine = newStation.line
            lastConfirmedStation = newStation
            return
        }
        if (prev.id == newStation.id) return

        if (prev.line == newStation.line) {
            val lineSize = repository.getStationsByLine(newStation.line).size
            var delta = newStation.seq - prev.seq
            if (newStation.line == "2호선" && kotlin.math.abs(delta) > lineSize / 2) {
                delta = -delta
            }
            if (delta != 0) {
                travelDirectionSign = if (delta > 0) 1 else -1
                prevConfirmedStation = prev
                lastConfirmedStation = newStation
                activeLine = newStation.line
            }
        } else if (lockedLine == null || lockedLine == newStation.shortLine) {
            val equivalentPrev = repository.getStationsByLine(newStation.line)
                .firstOrNull { StationRepository.cleanName(it.name) == StationRepository.cleanName(prev.name) }

            if (equivalentPrev != null && equivalentPrev.seq != newStation.seq) {
                travelDirectionSign = if (newStation.seq > equivalentPrev.seq) 1 else -1
                prevConfirmedStation = equivalentPrev
            } else {
                prevConfirmedStation = null
                travelDirectionSign = 0
            }
            lastConfirmedStation = newStation
            activeLine = newStation.line
        }
    }

    private fun inferDirectionFromBearing(
        current: Station,
        lineStations: List<Station>,
        bearing: Double
    ): Int {
        val idx = lineStations.indexOfFirst { it.id == current.id }
        if (idx == -1) return 0

        var forwardDiff = Double.MAX_VALUE
        var backwardDiff = Double.MAX_VALUE

        if (idx < lineStations.lastIndex) {
            val next = lineStations[idx + 1]
            val targetBearing = StationRepository.bearingDegrees(current.lat, current.lng, next.lat, next.lng)
            forwardDiff = StationRepository.angleDiffDegrees(bearing, targetBearing)
        }
        if (idx > 0) {
            val prev = lineStations[idx - 1]
            val targetBearing = StationRepository.bearingDegrees(current.lat, current.lng, prev.lat, prev.lng)
            backwardDiff = StationRepository.angleDiffDegrees(bearing, targetBearing)
        }

        return when {
            forwardDiff < 45.0 && forwardDiff < backwardDiff -> 1
            backwardDiff < 45.0 && backwardDiff < forwardDiff -> -1
            else -> 0
        }
    }
}
