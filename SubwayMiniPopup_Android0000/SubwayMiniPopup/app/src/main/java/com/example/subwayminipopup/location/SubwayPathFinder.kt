package com.example.subwayminipopup.location

import com.example.subwayminipopup.data.RouteMode
import com.example.subwayminipopup.data.RouteOption
import com.example.subwayminipopup.data.RoutePlan
import com.example.subwayminipopup.data.RouteSegment
import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationRepository
import java.util.PriorityQueue
import kotlin.math.roundToInt

/**
 * 시간 기준 최단 경로 탐색 (다익스트라).
 * - 역간 소요시간 = 정차 30초 + 실제 거리 / 노선별 운행속도(시간표 자료로 맞춤)
 * - 환승 = 5분 (걷기 + 대기), 같은 이름이라도 1km 넘게 떨어진 역은 환승으로 안 봄
 * - 6호선 응암순환처럼 한 방향으로만 도는 구간은 한쪽 방향 간선만 둠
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
            val oneWay = repo.isOneWay(line)
            for (i in 0 until list.size - 1) addRide(adj, list[i], list[i + 1], oneWay)
            if (repo.isCircular(line) && list.size > 2) addRide(adj, list.last(), list.first(), oneWay)
        }
        // 노선 끝에서 같은 열차로 이어지는 구간 (환승 아님)
        for ((from, to) in repo.continuations) addRide(adj, from, to, oneWay = true)
        repo.stations.groupBy { it.cleanName }.values.filter { it.size > 1 }.forEach { group ->
            for (a in group) for (b in group) {
                if (a.id != b.id && StationRepository.isTransferDistance(a, b)) {
                    adj.getValue(a.id).add(Edge(b, TRANSFER_SEC, true))
                }
            }
        }
        return adj
    }

    private fun addRide(adj: HashMap<String, MutableList<Edge>>, a: Station, b: Station, oneWay: Boolean) {
        val sec = rideSeconds(a, b)
        adj.getValue(a.id).add(Edge(b, sec, false))
        if (!oneWay) adj.getValue(b.id).add(Edge(a, sec, false))
    }

    /**
     * 빠른 길 / 환승 적은 길 / 역 적은 길 중 서로 다른 경로만 모아서 돌려줌.
     * 같은 선로(1호선 경인/경부, 5호선 갈래 등)를 쓰는 같은 경로이거나,
     * 이미 고른 경로보다 시간·환승·역 수 어느 것도 나은 게 없으면 합칩니다.
     */
    fun options(origin: Station, destinationName: String): List<RouteOption> {
        val groups = ArrayList<Pair<RoutePlan, MutableList<RouteMode>>>()
        for (mode in RouteMode.entries) {
            val p = plan(origin, destinationName, mode) ?: continue
            val key = routeKey(p)
            val same = groups.firstOrNull { (q, _) ->
                routeKey(q) == key || (q.totalSeconds <= p.totalSeconds && q.transfers <= p.transfers && q.totalStops <= p.totalStops)
            }
            if (same != null) same.second.add(mode) else groups.add(p to mutableListOf(mode))
        }
        return groups.map { (p, modes) -> RouteOption(p, modes) }
    }

    private fun routeKey(p: RoutePlan): String =
        p.segments.joinToString("|") { "${it.shortLine}:${it.from.cleanName}>${it.to.cleanName}" }

    /** 방식별 비용: 실제 시간 + 환승 벌점 (역 적은 길은 역 하나를 같은 비용으로 봄) */
    private fun cost(edge: Edge, mode: RouteMode): Int = when (mode) {
        RouteMode.FAST -> edge.seconds
        RouteMode.FEW_TRANSFERS -> if (edge.transfer) edge.seconds + FEW_TRANSFER_PENALTY_SEC else edge.seconds
        RouteMode.FEW_STOPS -> if (edge.transfer) STOPS_MODE_TRANSFER_COST else STOPS_MODE_STOP_COST
    }

    /** [origin]에서 [destinationName](역 이름)까지의 경로. 못 찾으면 null. */
    fun plan(origin: Station, destinationName: String, mode: RouteMode = RouteMode.FAST): RoutePlan? {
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
                val edgeCost = if (e.transfer && node.id == origin.id && e.to.shortLine == origin.shortLine) 0 else cost(e, mode)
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
        val startTransfer = isRealTransferAtOrigin(origin, segments)
        // 안내용 시간은 벌점 없이 실제 시간으로
        val transfers = (segments.size - 1).coerceAtLeast(0) + if (startTransfer) 1 else 0
        val realSeconds = segments.sumOf { it.seconds } + transfers * TRANSFER_SEC
        return RoutePlan(origin, segments, realSeconds, startTransfer)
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
                var sec = 0
                for (i in 0 until current.size - 1) sec += rideSeconds(current[i], current[i + 1])
                val first = current.first()
                // 방면은 구간 마지막 쪽 기준 (응암순환 → 본선으로 이어지면 '신내 방면')
                val a = current[current.size - 2]
                val b = current.last()
                segments.add(
                    RouteSegment(
                        line = first.line,
                        shortLine = first.shortLine,
                        colorHex = first.colorHex,
                        stations = current.toList(),
                        boundLabel = repo.directionLabel(b.line, repo.travelDirection(a, b, 1)),
                        seconds = sec,
                    )
                )
            }
            current = ArrayList()
        }
        for (st in path) {
            // 노선 항목이 바뀌어도 이름이 다르면 같은 열차로 이어진 것(응암순환), 같으면 환승
            if (current.isNotEmpty() && current.last().line != st.line && current.last().cleanName == st.cleanName) flush()
            current.add(st)
        }
        flush()
        return segments
    }

    companion object {
        /** 역 정차 시간 */
        const val DWELL_SEC = 30.0
        /** 환승 시간 (이동 + 대기) */
        const val TRANSFER_SEC = 300
        /** '환승 적은 길'에서 환승 1번에 더하는 벌점 (1시간 → 환승 수가 먼저, 같으면 시간 순) */
        private const val FEW_TRANSFER_PENALTY_SEC = 3600
        /** '역 적은 길'에서 역 1개 / 환승 1번 비용 */
        private const val STOPS_MODE_STOP_COST = 120
        private const val STOPS_MODE_TRANSFER_COST = 420

        fun rideSeconds(a: Station, b: Station): Int {
            val mps = if (a.line == b.line) a.mps else (a.mps + b.mps) / 2
            return (DWELL_SEC + StationRepository.distance(a, b) / mps).roundToInt().coerceAtLeast(60)
        }
    }
}
