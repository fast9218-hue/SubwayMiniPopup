package com.example.subwayminipopup.bus

import com.example.subwayminipopup.data.Fix
import com.example.subwayminipopup.data.SubwayRouteState
import org.json.JSONArray
import org.json.JSONObject

/**
 * 내가 정한 길 (버스·지하철을 차례로 이어서).
 * 예) 🚌 15·33·23번 제일시장 → 제물포역  ›  🚇 제물포 → 구로(수원 방면 갈아타기) → 명학
 */
data class MyTrip(val id: String, val name: String, val legs: List<TripLeg>) {
    val summary: String get() = legs.joinToString("  ›  ") { it.label }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name)
        .put("legs", JSONArray().apply { legs.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject): MyTrip? = runCatching {
            val a = o.getJSONArray("legs")
            MyTrip(o.getString("id"), o.optString("name"), List(a.length()) { TripLeg.fromJson(a.getJSONObject(it)) }.filterNotNull())
                .takeIf { it.legs.isNotEmpty() }
        }.getOrNull()

        fun fromJsonString(s: String?): MyTrip? = if (s.isNullOrBlank()) null else runCatching { fromJson(JSONObject(s)) }.getOrNull()

        fun listFromJson(s: String?): List<MyTrip> = runCatching {
            val a = JSONArray(s ?: "[]")
            List(a.length()) { fromJson(a.getJSONObject(it)) }.filterNotNull()
        }.getOrDefault(emptyList())

        fun listToJson(list: List<MyTrip>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
    }
}

/** 길의 한 구간 */
sealed class TripLeg {
    abstract val label: String
    abstract fun toJson(): JSONObject

    /** 버스 구간: 같은 곳에서 타서 같은 곳에서 내리는 버스 여러 대 중 아무거나 */
    data class Bus(val rides: List<BusRide>) : TripLeg() {
        val routeNames: String get() = rides.joinToString("·") { it.route.name }
        val boardName: String get() = rides.first().board.name
        val alightName: String get() = rides.first().alight.name
        override val label: String get() = "🚌 ${routeNames}번 $boardName → $alightName"
        override fun toJson(): JSONObject = JSONObject().put("type", "bus")
            .put("rides", JSONArray().apply { rides.forEach { put(it.toJson()) } })
    }

    /** 지하철 구간: [from]에서 [to]까지, [via] 역에서 갈아탐 (사용자가 정한 차례) */
    data class Subway(val from: String, val to: String, val via: List<String>) : TripLeg() {
        override val label: String get() = "🚇 " + (listOf(from) + via + listOf(to)).joinToString(" → ")
        override fun toJson(): JSONObject = JSONObject().put("type", "subway")
            .put("from", from).put("to", to).put("via", JSONArray(via))
    }

    companion object {
        fun fromJson(o: JSONObject): TripLeg? = runCatching {
            when (o.getString("type")) {
                "bus" -> {
                    val a = o.getJSONArray("rides")
                    val rides = List(a.length()) { BusRide.fromJson(a.getJSONObject(it)) }.filterNotNull()
                    if (rides.isEmpty()) null else Bus(rides)
                }
                "subway" -> {
                    val v = o.optJSONArray("via") ?: JSONArray()
                    Subway(o.getString("from"), o.getString("to"), List(v.length()) { v.getString(it) })
                }
                else -> null
            }
        }.getOrNull()
    }
}

/**
 * 버스 구간 따라가기: 탈 수 있는 버스가 여러 대면 다 같이 계산하다가,
 * 실제로 움직이는 길과 가장 잘 맞는 버스를 '탄 버스'로 봄.
 */
class BusLegTracker(val rides: List<BusRide>, alertStopsBefore: Int = 2) {
    val trackers = rides.map { BusRideTracker(it, alertStopsBefore) }
    private var chosen = 0

    val active: BusRideTracker get() = trackers[chosen]
    val ride: BusRide get() = active.ride
    val isWaiting: Boolean get() = trackers.none { !it.isWaiting && !it.isOffRoute }
    val names: String get() = rides.joinToString("·") { it.route.name }

    /** 기다리는 동안 보여줄 도착 정보 ("15번 3분 후 · 33번 7분 후") */
    var waitingInfo: String? = null
        set(v) {
            field = v
            trackers.forEach { it.waitingInfo = v }
        }

    var alertStopsBefore: Int = alertStopsBefore
        set(v) {
            field = v
            trackers.forEach { it.alertStopsBefore = v }
        }

    fun onFix(fix: Fix): SubwayRouteState {
        trackers.forEach { it.onFix(fix) }
        pick()
        return decorate(active.state(fix.timeMs))
    }

    fun tick(nowMs: Long): SubwayRouteState? {
        var changed = false
        trackers.forEachIndexed { i, t -> if (t.tick(nowMs) != null && i == chosen) changed = true }
        return if (changed) decorate(active.state(nowMs)) else null
    }

    fun state(nowMs: Long): SubwayRouteState = decorate(active.state(nowMs))

    fun previewState(base: SubwayRouteState, offset: Int): SubwayRouteState = active.previewState(base, offset)

    /** 탄 버스 고르기: 탔고 노선 위에 있는 것 중 길에 가장 가까운 것 (한 번 정하면 크게 틀리기 전엔 유지) */
    private fun pick() {
        if (trackers.size == 1) return
        val ok = trackers.indices.filter { !trackers[it].isWaiting && !trackers[it].isOffRoute }
        if (ok.isEmpty()) return
        val cur = trackers[chosen]
        val best = ok.minBy { trackers[it].distEma }
        if (chosen !in ok || trackers[best].distEma + 40 < cur.distEma) chosen = best
    }

    private fun decorate(s: SubwayRouteState): SubwayRouteState {
        if (trackers.size == 1 || !isWaiting) return s
        // 아직 안 탔으면 노선 번호를 모두 보여줌
        val wait = "🚏 ${rides.first().board.name}에서 ${names}번 기다리는 중" + (waitingInfo?.let { " · $it" } ?: "")
        return s.copy(shortLine = names, statusMessage = if (s.busWaiting) wait else s.statusMessage)
    }
}
