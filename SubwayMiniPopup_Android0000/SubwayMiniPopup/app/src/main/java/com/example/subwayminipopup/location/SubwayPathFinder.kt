package com.example.subwayminipopup.location

import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.RouteSegment
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationRepository
import java.util.PriorityQueue
import kotlin.math.roundToInt

/**
 * 시간 기준 최단 경로 탐색 (다익스트라).
 * - 역간 소요시간 = 정차 30초 + 실제 거리 / 운행속도
 * - 환승 = 5분 (걷기 + 대기)
 * 원본은 "역 수 × 2분"으로만 계산해서 장거리 구간 ETA가 크게 틀렸습니다.
 */
class SubwayPathFinder(private val repo: StationRepository) {

    private class Edge(val to: Station, val seconds: Int, val transfer: Boolean)

    private val adjacency: Map<String, List<Edge>> by lazy { buildGraph() }

    private fun buildGraph(): Map<String, List<Edge>> {
        val adj = HashMap<String, MutableList<Edge>>(repo.stations.size * 2)
        repo.stations.forEach { adj[it.id] = ArrayList(4) }
        for (line in repo.stations.map { it.line }.distinct()) {
            val list = repo.lineStations(line)
            for (i in 0 until list.size - 1) addRide(adj, list[i], list[i + 1])
            if (repo.isCircular(line) && list.size > 2) addRide(adj, list.last(), list.first())
        }
        repo.stations.groupBy { it.cleanName }.values.filter { it.size > 1 }.forEach { group ->
            for (a in group) for (b in group) {
                if (a.id != b.id) adj.getValue(a.id).add(Edge(b, TRANSFER_SEC, true))
            }
        }
        return adj
    }

    private fun addRide(adj: HashMap<String, MutableList<Edge>>, a: Station, b: Station) {
        val sec = rideSeconds(a, b)
        adj.getValue(a.id).add(Edge(b, sec, false))
        adj.getValue(b.id).add(Edge(a, sec, false))
    }

    /** [origin]에서 [destinationName](역 이름)까지의 경로. 못 찾으면 null. */
    fun plan(origin: Station, destinationName: String): RoutePlan? {
        val target = StationRepository.cleanName(destinationName)
        if (target.isBlank()) return null
        if (origin.cleanName == target) return RoutePlan(origin, emptyList(), 0)

        val dist = HashMap<String, Int>()
        val prev = HashMap<String, Station>()
        val pq = PriorityQueue<Pair<Station, Int>>(compareBy { it.second })
        dist[origin.id] = 0
        pq.add(origin to 0)
        var found: Station? = null
        while (pq.isNotEmpty()) {
            val (node, cost) = pq.poll()!!
            if (cost > (dist[node.id] ?: Int.MAX_VALUE)) continue
            if (node.cleanName == target) {
                found = node
                break
            }
            for (e in adjacency[node.id].orEmpty()) {
                // 출발역에서 같은 계열 노선(예: 1호선 ↔ 1호선(경부))으로 바꾸는 건 '어느 열차를 타느냐'일 뿐이라 비용 0
                val edgeCost = if (e.transfer && node.id == origin.id && e.to.shortLine == origin.shortLine) 0 else e.seconds
                val nc = cost + edgeCost
                if (nc < (dist[e.to.id] ?: Int.MAX_VALUE)) {
                    dist[e.to.id] = nc
                    prev[e.to.id] = node
                    pq.add(e.to to nc)
                }
            }
        }
        val end = found ?: return null

        val path = ArrayList<Station>()
        var cur: Station? = end
        while (cur != null) {
            path.add(cur)
            cur = prev[cur.id]
        }
        path.reverse()
        val segments = buildSegments(path)
        return RoutePlan(origin, segments, dist[end.id] ?: 0, isRealTransferAtOrigin(origin, segments))
    }

    /**
     * 출발역에서 노선이 바뀌는 경로가 '진짜 환승'인지 판단.
     * 1호선 ↔ 1호선(경부)처럼 같은 선로를 함께 쓰는 구간이면, 다음 역이 원래 노선에서도
     * 바로 옆 역이므로 같은 열차로 계속 가는 것으로 봅니다.
     */
    private fun isRealTransferAtOrigin(origin: Station, segments: List<RouteSegment>): Boolean {
        val first = segments.firstOrNull() ?: return false
        if (first.line == origin.line) return false
        if (first.shortLine != origin.shortLine) return true
        val next = first.stations.getOrNull(1) ?: return true
        val around = listOfNotNull(repo.neighbor(origin, 1), repo.neighbor(origin, -1))
        return around.none { it.cleanName == next.cleanName }
    }

    private fun buildSegments(path: List<Station>): List<RouteSegment> {
        val segments = ArrayList<RouteSegment>()
        var current = ArrayList<Station>()
        fun flush() {
            if (current.size >= 2) {
                val dir = repo.directionBetween(current[0], current[1])
                var sec = 0
                for (i in 0 until current.size - 1) sec += rideSeconds(current[i], current[i + 1])
                val first = current.first()
                segments.add(
                    RouteSegment(
                        line = first.line,
                        shortLine = first.shortLine,
                        colorHex = first.colorHex,
                        stations = current.toList(),
                        boundLabel = repo.directionLabel(first.line, dir),
                        seconds = sec,
                    )
                )
            }
            current = ArrayList()
        }
        for (st in path) {
            if (current.isNotEmpty() && current.last().line != st.line) flush()
            current.add(st)
        }
        flush()
        return segments
    }

    companion object {
        /** 역 정차 시간 */
        const val DWELL_SEC = 30.0
        /** 평균 주행 속도 (m/s, 약 38km/h) */
        const val CRUISE_MPS = 10.5
        /** 환승 시간 (이동 + 대기) */
        const val TRANSFER_SEC = 300

        fun rideSeconds(a: Station, b: Station): Int =
            (DWELL_SEC + StationRepository.distance(a, b) / CRUISE_MPS).roundToInt().coerceAtLeast(60)
    }
}
