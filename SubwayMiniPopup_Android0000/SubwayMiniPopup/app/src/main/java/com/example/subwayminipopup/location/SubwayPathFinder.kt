package com.example.subwayminipopup.location

import com.example.subwayminipopup.data.Station
import com.example.subwayminipopup.data.StationRepository
import java.util.ArrayDeque

data class RouteGuidance(
    val remainingStops: Int,
    val nextTransferStation: String?,
    val nextTransferToLine: String?,
    val nextTransferBound: String?
)

class SubwayPathFinder(private val repository: StationRepository) {

    private data class Edge(val toId: String, val isTransfer: Boolean)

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
            return RouteGuidance(0, null, null, null)
        }

        val dist = HashMap<String, Int>()
        val parent = HashMap<String, String?>()
        val deque = ArrayDeque<String>()

        dist[currentStation.id] = 0
        parent[currentStation.id] = null
        deque.addFirst(currentStation.id)

        var goalId: String? = null

        while (deque.isNotEmpty()) {
            val u = deque.removeFirst()
            val uStation = stationById[u] ?: continue
            if (StationRepository.cleanName(uStation.name) == destClean) {
                goalId = u
                break
            }
            val uCost = dist[u] ?: continue
            for (edge in adjacency[u].orEmpty()) {
                val w = if (edge.isTransfer) 10 else 1
                val newCost = uCost + w
                val oldCost = dist[edge.toId]
                if (oldCost == null || newCost < oldCost) {
                    dist[edge.toId] = newCost
                    parent[edge.toId] = u
                    if (w == 1) deque.addFirst(edge.toId) else deque.addLast(edge.toId)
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
        if (path.size < 2) return RouteGuidance(0, null, null, null)

        var stops = 0
        var firstTransferStation: String? = null
        var firstTransferLine: String? = null
        var firstTransferBound: String? = null

        for (i in 0 until path.lastIndex) {
            val a = path[i]
            val b = path[i + 1]
            if (a.line != b.line) {
                if (firstTransferStation == null) {
                    firstTransferStation = StationRepository.cleanName(a.name)
                    firstTransferLine = b.shortLine
                    // 환승 후 다음 역(path[i + 2])을 이용해 갈아탈 방면(종점) 계산
                    val nextOnNewLine = path.getOrNull(i + 2)
                    if (nextOnNewLine != null && nextOnNewLine.line == b.line) {
                        firstTransferBound = computeBoundLabel(b, nextOnNewLine)
                    }
                }
            } else {
                stops += 1
            }
        }

        return RouteGuidance(
            remainingStops = stops,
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
