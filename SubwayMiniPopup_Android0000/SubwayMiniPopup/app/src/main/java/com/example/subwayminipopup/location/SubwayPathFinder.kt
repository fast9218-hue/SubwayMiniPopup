package com.example.subwayminipopup.location

import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationRepository
import java.util.PriorityQueue

data class RouteGuidance(
    val remainingStops: Int,
    val transferCount: Int,
    val estimatedMinutes: Int,
    val nextTransferStation: String?,
    val nextTransferToLine: String?,
    val nextTransferBound: String?
)

/**
 * 다익스트라(Dijkstra) 최단 시간 경로 탐색기
 * - 일반 역간 이동: 2분
 * - 타 노선 환승(이동+대기): 7분 가중치 (실제 체감 환승 시간 반영)
 */
class SubwayPathFinder(private val repository: StationRepository) {

    private data class Edge(val toId: String, val isTransfer: Boolean)
    private data class NodeCost(val id: String, val cost: Int) : Comparable<NodeCost> {
        override fun compareTo(other: NodeCost): Int = this.cost.compareTo(other.cost)
    }

    private val stationById: Map<String, Station> by lazy {
        repository.getAllStations().associateBy { it.id }
    }

    private val adjacency: Map<String, List<Edge>> by lazy { buildGraph() }

    private fun buildGraph(): Map<String, List<Edge>> {
        val adj = HashMap<String, MutableList<Edge>>()
        val all = repository.getAllStations()
        all.forEach { adj[it.id] = mutableListOf() }

        val byLine = all.groupBy { it.line }
        byLine.forEach { (line, list) ->
            val sorted = list.sortedBy { it.seq }
            for (i in 0 until sorted.lastIndex) {
                val a = sorted[i].id
                val b = sorted[i + 1].id
                adj[a]?.add(Edge(b, isTransfer = false))
                adj[b]?.add(Edge(a, isTransfer = false))
            }
            if (line == "2호선" && sorted.size > 2) {
                val first = sorted.first().id
                val last = sorted.last().id
                adj[first]?.add(Edge(last, isTransfer = false))
                adj[last]?.add(Edge(first, isTransfer = false))
            }
        }

        val byCleanName = all.groupBy { StationRepository.cleanName(it.name) }
        byCleanName.values.forEach { group ->
            if (group.size > 1) {
                for (i in group.indices) {
                    for (j in i + 1 until group.size) {
                        val a = group[i]
                        val b = group[j]
                        adj[a.id]?.add(Edge(b.id, isTransfer = true))
                        adj[b.id]?.add(Edge(a.id, isTransfer = true))
                    }
                }
            }
        }
        return adj
    }

    fun findGuidance(currentStation: Station, destinationName: String): RouteGuidance? {
        val destClean = StationRepository.cleanName(destinationName)
        if (destClean.isBlank()) return null
        if (StationRepository.cleanName(currentStation.name) == destClean) {
            return RouteGuidance(0, 0, 0, null, null, null)
        }

        val dist = HashMap<String, Int>()
        val parent = HashMap<String, String?>()
        val pq = PriorityQueue<NodeCost>()

        dist[currentStation.id] = 0
        parent[currentStation.id] = null
        pq.add(NodeCost(currentStation.id, 0))

        var goalId: String? = null

        while (pq.isNotEmpty()) {
            val (u, uCost) = pq.poll() ?: break
            val bestRecorded = dist[u] ?: Int.MAX_VALUE
            if (uCost > bestRecorded) continue

            val uStation = stationById[u] ?: continue
            if (StationRepository.cleanName(uStation.name) == destClean) {
                goalId = u
                break
            }

            for (edge in adjacency[u].orEmpty()) {
                val weight = if (edge.isTransfer) 7 else 2
                val newCost = uCost + weight
                val oldCost = dist[edge.toId]
                if (oldCost == null || newCost < oldCost) {
                    dist[edge.toId] = newCost
                    parent[edge.toId] = u
                    pq.add(NodeCost(edge.toId, newCost))
                }
            }
        }

        val finalGoal = goalId ?: return null
        val path = mutableListOf<Station>()
        var cur: String? = finalGoal
        while (cur != null) {
            stationById[cur]?.let { path.add(it) }
            cur = parent[cur]
        }
        path.reverse()
        if (path.size < 2) return RouteGuidance(0, 0, 0, null, null, null)

        var stops = 0
        var transfers = 0
        var firstTransferStation: String? = null
        var firstTransferLine: String? = null
        var firstTransferBound: String? = null

        for (i in 0 until path.lastIndex) {
            val a = path[i]
            val b = path[i + 1]
            if (a.line != b.line) {
                transfers += 1
                if (firstTransferStation == null) {
                    firstTransferStation = StationRepository.cleanName(a.name)
                    firstTransferLine = b.shortLine
                    val nextOnNewLine = path.getOrNull(i + 2)
                    if (nextOnNewLine != null && nextOnNewLine.line == b.line) {
                        firstTransferBound = computeBoundLabel(b, nextOnNewLine)
                    }
                }
            } else {
                stops += 1
            }
        }

        val etaMinutes = (stops * 2 + transfers * 5).coerceAtLeast(1)

        return RouteGuidance(
            remainingStops = stops,
            transferCount = transfers,
            estimatedMinutes = etaMinutes,
            nextTransferStation = firstTransferStation,
            nextTransferToLine = firstTransferLine,
            nextTransferBound = firstTransferBound
        )
    }

    private fun computeBoundLabel(from: Station, to: Station): String {
        val lineStations = repository.getStationsByLine(from.line)
        if (lineStations.isEmpty()) return ""
        val size = lineStations.size
        var delta = to.seq - from.seq
        if (from.line == "2호선") {
            if (kotlin.math.abs(delta) > size / 2) delta = -delta
            return if (delta > 0) "외선순환" else "내선순환"
        }
        val terminal = if (delta > 0) lineStations.lastOrNull() else lineStations.firstOrNull()
        return terminal?.name?.let { "${StationRepository.cleanName(it)} 방면" } ?: ""
    }
}
