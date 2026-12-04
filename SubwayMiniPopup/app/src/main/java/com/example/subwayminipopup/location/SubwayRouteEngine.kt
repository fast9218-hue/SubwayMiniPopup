package com.example.subwayminipopup.location

import android.location.Location
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.SubwayRouteState

/**
 * GPS/네트워크 위치와 이동 방향(Bearing) + 직전 역 이력을 결합해
 * 현재 어느 역에서 어느 역으로 이동 중인지 추론합니다.
 */
class SubwayRouteEngine(private val repository: StationRepository) {

    private var activeLine: String? = null
    private var lastConfirmedStation: Station? = null
    private var prevConfirmedStation: Station? = null
    private var travelDirectionSign: Int = 0 // +1: seq 증가 방향, -1: seq 감소 방향, 0: 미확정
    private var lastFixTimeMs: Long = 0L

    companion object {
        private const val ARRIVAL_RADIUS_M = 420.0
        private const val CORRIDOR_RADIUS_M = 2500.0
        private const val SIGNAL_STALE_MS = 25_000L
    }

    fun reset() {
        activeLine = null
        lastConfirmedStation = null
        prevConfirmedStation = null
        travelDirectionSign = 0
        lastFixTimeMs = 0L
    }

    fun onLocationUpdate(location: Location): SubwayRouteState {
        val now = System.currentTimeMillis()
        lastFixTimeMs = now

        val nearestList = repository.findNearestStations(location.latitude, location.longitude, limit = 6)
        if (nearestList.isEmpty()) {
            return SubwayRouteState(statusMessage = "역 데이터를 불러오지 못했습니다.")
        }

        // 현재 탑승 중인 노선이 있다면 환승역에서 노선이 튀지 않도록 우선 매칭
        val matchedPair = selectBestStation(nearestList)
        val nearest = matchedPair.first
        val distanceM = matchedPair.second.toInt()

        if (distanceM > CORRIDOR_RADIUS_M) {
            return SubwayRouteState(
                line = nearest.line,
                shortLine = nearest.shortLine,
                lineColorHex = nearest.colorHex,
                currentStation = nearest,
                distanceMeters = distanceM,
                statusMessage = "지하철 노선 반경 밖 (가장 가까운 역: ${nearest.name}, ${distanceM}m)"
            )
        }

        // 역 반경 내에 진입했을 때 현재역/이전역/방향 갱신
        if (distanceM <= ARRIVAL_RADIUS_M) {
            updateConfirmedStation(nearest)
        }

        // GPS 이동 각도(Bearing)가 있고 아직 방향이 미확정이면 인접역 각도와 비교해 방향 추론
        val current = lastConfirmedStation ?: nearest
        val lineStations = repository.getStationsByLine(current.line)
        if (travelDirectionSign == 0 && location.hasBearing() && location.speed > 3.0f) {
            travelDirectionSign = inferDirectionFromBearing(current, lineStations, location.bearing.toDouble())
        }

        val currentIdx = lineStations.indexOfFirst { it.id == current.id }
        val prevStation = when {
            prevConfirmedStation != null && prevConfirmedStation?.line == current.line -> prevConfirmedStation
            travelDirectionSign == 1 && currentIdx > 0 -> lineStations[currentIdx - 1]
            travelDirectionSign == -1 && currentIdx in 0 until lineStations.lastIndex -> lineStations[currentIdx + 1]
            else -> null
        }
        val nextStation = when {
            travelDirectionSign == 1 && currentIdx in 0 until lineStations.lastIndex -> lineStations[currentIdx + 1]
            travelDirectionSign == -1 && currentIdx > 0 -> lineStations[currentIdx - 1]
            else -> null
        }

        val terminalName = when (travelDirectionSign) {
            1 -> lineStations.lastOrNull()?.name?.let { "$it 방면" } ?: "하행/순환"
            -1 -> lineStations.firstOrNull()?.name?.let { "$it 방면" } ?: "상행/내선"
            else -> "방향 확인 중 (다음 역 통과 시 자동 확정)"
        }

        val inTransit = distanceM > ARRIVAL_RADIUS_M
        val statusMsg = when {
            nextStation != null && inTransit ->
                "${current.name} → ${nextStation.name} 이동 중 (현 위치 기준 ${distanceM}m)"
            nextStation != null ->
                "현재 ${current.name}역 부근 · 다음 역 ${nextStation.name}"
            else ->
                "현재 ${current.name}역 부근 (${distanceM}m)"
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
            isInTransit = inTransit,
            isSignalWeak = false,
            statusMessage = statusMsg
        )
    }

    fun markSignalWeakIfStale(currentState: SubwayRouteState): SubwayRouteState {
        if (lastFixTimeMs == 0L) return currentState
        val elapsed = System.currentTimeMillis() - lastFixTimeMs
        if (elapsed < SIGNAL_STALE_MS) return currentState
        val cur = currentState.currentStation ?: return currentState
        val next = currentState.nextStation
        val msg = if (next != null) {
            "지하 구간(GPS 약함) · ${cur.name} → ${next.name} 이동 유지 중"
        } else {
            "지하 구간(GPS 약함) · ${cur.name}역 기준 대기 중"
        }
        return currentState.copy(isSignalWeak = true, statusMessage = msg)
    }

    private fun selectBestStation(candidates: List<Pair<Station, Double>>): Pair<Station, Double> {
        val currentActive = activeLine ?: return candidates.first()
        val sameLineCandidate = candidates.firstOrNull {
            it.first.line == currentActive && it.second <= ARRIVAL_RADIUS_M * 1.4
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
            val delta = newStation.seq - prev.seq
            if (delta != 0) {
                travelDirectionSign = if (delta > 0) 1 else -1
                prevConfirmedStation = prev
                lastConfirmedStation = newStation
                activeLine = newStation.line
            }
        } else {
            // 다른 노선으로 환승한 경우
            prevConfirmedStation = null
            lastConfirmedStation = newStation
            activeLine = newStation.line
            travelDirectionSign = 0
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
