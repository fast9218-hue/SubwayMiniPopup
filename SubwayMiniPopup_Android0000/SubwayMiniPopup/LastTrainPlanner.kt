package com.example.subwayminipopup.location

import com.example.subwayminipopup.data.DayKind
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.ServiceDay
import com.example.subwayminipopup.data.StationRepository
import com.example.subwayminipopup.data.TripExtras

/** 경로 막차 계산 결과 */
data class LastTrainInfo(
    /** 지금 있는 곳(출발역)에서 늦어도 이때는 출발해야 함 (운행일 기준 분) */
    val latestDepartMin: Int,
    val latestDepartText: String,
    /** 막차가 가장 빠듯한 탑승역과 노선 */
    val station: String,
    val line: String,
    /** 그 역에서 그 방향 막차 시각 */
    val stationLastText: String,
    /** 지금부터 남은 분 (음수면 이미 지남) */
    val minutesLeft: Int,
    val day: DayKind,
    /** 가장 빠듯한 곳이 첫 탑승역(지금 역)인지, 갈아탈 역인지 */
    val atFirstBoarding: Boolean,
    /** 모든 구간 막차 자료가 있음 (없으면 아는 구간만 계산) */
    val complete: Boolean,
) {
    /** 화면 한 줄 */
    fun summary(): String = when {
        minutesLeft < 0 && atFirstBoarding -> "⚠️ 오늘 막차가 끊겼을 수 있어요 ($station $line 막차 $stationLastText)"
        minutesLeft < 0 -> "⚠️ $station 환승 막차($line $stationLastText)를 놓칠 수 있어요"
        atFirstBoarding -> "🌙 막차까지 ${minutesLeft}분 · $station $line 막차 $stationLastText"
        else -> "🌙 막차까지 ${minutesLeft}분 · 늦어도 $latestDepartText 출발 ($station $line 막차 $stationLastText)"
    }
}

/**
 * 경로의 각 구간마다 '그 역에서 그 방향 마지막 열차'를 보고, 출발역에서 늦어도 언제 타야 하는지 계산.
 * - 구간 첫 역의 막차와, 구간 끝 바로 앞 역에서 끝 역 쪽으로 가는 막차(중간에서 끝나는 막차 걸러내기) 중 빠른 쪽
 * - 앞 구간 이동 시간 + 환승 5분을 빼서 출발역 기준으로 바꿈
 * 자료: 서울교통공사 1~9호선 시간표. 다른 노선 구간은 계산에서 빠짐.
 */
object LastTrainPlanner {

    fun compute(plan: RoutePlan, repo: StationRepository, nowMs: Long, onBoard: Boolean = false): LastTrainInfo? {
        if (plan.isArrived || !TripExtras.loaded) return null
        val day = ServiceDay.dayKind(nowMs)
        val now = ServiceDay.nowMinutes(nowMs)
        var offsetSec = if (plan.startsWithTransfer) SubwayPathFinder.TRANSFER_SEC else 0
        var best: LastTrainInfo? = null
        var complete = true
        plan.segments.forEachIndexed { i, seg ->
            // 이미 타고 가는 첫 구간은 막차 걱정 없음
            val skip = i == 0 && onBoard && !plan.startsWithTransfer
            if (!skip && seg.stations.size >= 2) {
                val limit = segmentLimit(seg.stations, repo, day)
                if (limit == null) {
                    complete = false
                } else {
                    val depart = limit.first - ceilMin(offsetSec)
                    if (best == null || depart < best!!.latestDepartMin) {
                        best = LastTrainInfo(
                            latestDepartMin = depart,
                            latestDepartText = ServiceDay.format(depart),
                            station = seg.from.cleanName,
                            line = seg.shortLine,
                            stationLastText = limit.second,
                            minutesLeft = depart - now,
                            day = day,
                            atFirstBoarding = i == 0 && !onBoard,
                            complete = true,
                        )
                    }
                }
            }
            offsetSec += seg.seconds + if (i < plan.segments.size - 1) SubwayPathFinder.TRANSFER_SEC else 0
        }
        return best?.copy(complete = complete)
    }

    /**
     * 한 구간을 끝까지 갈 수 있는 마지막 탑승 시각 (구간 첫 역 기준, 운행일 분) 과 표시용 시각.
     * 첫 역 막차가 중간에서 끝나는 열차일 수 있어서, 끝 역 바로 앞 역에서 끝 역 쪽으로 가는 막차로도 확인.
     */
    fun segmentLimit(st: List<com.example.subwayminipopup.data.Station>, repo: StationRepository, day: DayKind): Pair<Int, String>? {
        val a = st[0]
        val fromLast = TripExtras.lastTrain(a.id, repo.directionAlong(a, st[1]), day)
        var limit = fromLast?.let { ServiceDay.toMinutes(it) }
        if (st.size >= 3) {
            val ep = st[st.size - 2]
            val epLast = TripExtras.lastTrain(ep.id, repo.directionAlong(ep, st.last()), day)
            val epMin = epLast?.let { ServiceDay.toMinutes(it) }
            if (epMin != null) {
                var ride = 0
                for (k in 0 until st.size - 2) ride += SubwayPathFinder.rideSeconds(st[k], st[k + 1])
                val v = epMin - ceilMin(ride)
                if (limit == null || v < limit) limit = v
            }
        }
        return limit?.let { it to ServiceDay.format(it) }
    }

    private fun ceilMin(sec: Int) = (sec + 59) / 60
}
