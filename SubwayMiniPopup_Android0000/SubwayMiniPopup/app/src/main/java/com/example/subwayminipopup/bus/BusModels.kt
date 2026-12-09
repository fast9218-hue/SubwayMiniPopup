package com.example.subwayminipopup.bus

import com.example.subwayminipopup.data.Station
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 버스 정보를 주는 곳 (지역마다 공공데이터가 따로 있음) */
enum class BusRegion(val label: String) {
    SEOUL("서울"),
    GYEONGGI("경기"),
    INCHEON("인천");

    companion object {
        fun from(name: String?): BusRegion = entries.firstOrNull { it.name == name } ?: SEOUL
    }
}

/** 버스 노선 하나 */
data class BusRoute(
    val region: BusRegion,
    val id: String,
    /** 노선 번호. 예: "472", "M7106", "9-3" */
    val name: String,
    /** 간선·지선·광역·좌석·마을 … */
    val typeName: String,
    val colorHex: String,
    val start: String? = null,
    val end: String? = null,
    /** 운행 지역 (경기도 노선에서 "수원" 같은 것) */
    val area: String? = null,
) {
    val key: String get() = "${region.name}:$id"
    val subtitle: String
        get() = listOfNotNull(
            "${region.label} $typeName".trim(),
            if (start != null && end != null) "$start ↔ $end" else area,
        ).joinToString(" · ")

    fun toJson(): JSONObject = JSONObject()
        .put("region", region.name).put("id", id).put("name", name).put("type", typeName)
        .put("color", colorHex).put("start", start ?: "").put("end", end ?: "").put("area", area ?: "")

    companion object {
        fun fromJson(o: JSONObject) = BusRoute(
            BusRegion.from(o.optString("region")), o.optString("id"), o.optString("name"),
            o.optString("type"), o.optString("color").ifBlank { BusColors.DEFAULT },
            o.optString("start").ifBlank { null }, o.optString("end").ifBlank { null },
            o.optString("area").ifBlank { null },
        )
    }
}

/** 정류장 하나. 노선 경유 목록에서 오면 [seq]·[turn]이 있음 */
data class BusStop(
    val region: BusRegion,
    /** 지역 시스템 안의 정류장 아이디 */
    val id: String,
    /** 정류장 번호 (표지판에 있는 다섯 자리 숫자). 서울은 도착 정보를 이 번호로 물어봄 */
    val number: String?,
    val name: String,
    val lat: Double,
    val lng: Double,
    val seq: Int = 0,
    /** 회차 지점 (여기서 버스가 돌아 나감) */
    val turn: Boolean = false,
    /** 이 정류장에서 버스가 가는 쪽 ("○○ 방면") */
    val toward: String? = null,
    /** 내 위치에서 거리 (주변 정류장 찾기에서만) */
    val distanceM: Int? = null,
    /** 인천처럼 도시 코드가 필요한 곳 */
    val cityCode: String? = null,
) {
    val key: String get() = "${region.name}:$id"
    val hasPosition: Boolean get() = lat in 33.0..39.5 && lng in 124.0..132.0

    fun toJson(): JSONObject = JSONObject()
        .put("region", region.name).put("id", id).put("no", number ?: "").put("name", name)
        .put("lat", lat).put("lng", lng).put("seq", seq).put("turn", turn)
        .put("toward", toward ?: "").put("city", cityCode ?: "")

    companion object {
        fun fromJson(o: JSONObject) = BusStop(
            BusRegion.from(o.optString("region")), o.optString("id"), o.optString("no").ifBlank { null },
            o.optString("name"), o.optDouble("lat", 0.0), o.optDouble("lng", 0.0),
            o.optInt("seq"), o.optBoolean("turn"), o.optString("toward").ifBlank { null },
            null, o.optString("city").ifBlank { null },
        )
    }
}

/** 정류장에 오는 버스 하나 (노선별로 첫 번째·두 번째 버스) */
data class BusArrival(
    val routeId: String,
    val routeName: String,
    val typeName: String,
    val colorHex: String,
    /** "○○ 방면" */
    val toward: String?,
    /** "3분 후 · 2정거장 전", "곧 도착", "운행 종료" */
    val first: String,
    val second: String?,
    /** 정렬용 (초). 정보 없으면 큰 값 */
    val sortSec: Int,
)

/**
 * 타고 갈 버스 한 번: 노선 + 경유 정류장 전체 + 탈 곳·내릴 곳.
 * 정류장 목록을 통째로 들고 있어서, 타고 가는 동안에는 인터넷이 없어도 따라갈 수 있음.
 */
data class BusRide(
    val route: BusRoute,
    val stops: List<BusStop>,
    val boardIndex: Int,
    val alightIndex: Int,
) {
    val board: BusStop get() = stops[boardIndex]
    val alight: BusStop get() = stops[alightIndex]
    val stopCount: Int get() = alightIndex - boardIndex
    val isValid: Boolean get() = boardIndex in stops.indices && alightIndex in stops.indices && alightIndex > boardIndex

    /** 버스가 가는 쪽 이름: 내릴 곳 다음의 회차점(없으면 종점) */
    val towardName: String
        get() {
            stops.getOrNull(boardIndex)?.toward?.let { return it }
            for (i in alightIndex until stops.size) if (stops[i].turn) return stops[i].name
            return stops.last().name
        }

    val summary: String get() = "${route.name}번 · ${board.name} → ${alight.name} (${stopCount}정거장)"

    fun toJson(): JSONObject = JSONObject()
        .put("route", route.toJson())
        .put("stops", JSONArray().apply { stops.forEach { put(it.toJson()) } })
        .put("board", boardIndex).put("alight", alightIndex)

    /** 앱 지하철 화면·전광판에 그대로 쓰려고 정류장을 '역' 모양으로 */
    fun stationAt(i: Int): Station {
        val s = stops[i]
        return Station(
            id = "BUS:${route.key}:$i",
            name = s.name,
            line = "버스 ${route.name}",
            shortLine = route.name,
            colorHex = route.colorHex,
            seq = i,
            lat = s.lat,
            lng = s.lng,
        )
    }

    companion object {
        fun fromJson(o: JSONObject): BusRide? = runCatching {
            val arr = o.getJSONArray("stops")
            BusRide(
                BusRoute.fromJson(o.getJSONObject("route")),
                List(arr.length()) { BusStop.fromJson(arr.getJSONObject(it)) },
                o.getInt("board"), o.getInt("alight"),
            ).takeIf { it.isValid }
        }.getOrNull()

        fun fromJsonString(s: String?): BusRide? =
            if (s.isNullOrBlank()) null else runCatching { fromJson(JSONObject(s)) }.getOrNull()
    }
}

/** 즐겨찾기 (노선 또는 정류장) */
data class BusFavorite(val route: BusRoute? = null, val stop: BusStop? = null) {
    val key: String get() = route?.let { "R:${it.key}" } ?: "S:${stop?.key}"

    fun toJson(): JSONObject = JSONObject().apply {
        route?.let { put("route", it.toJson()) }
        stop?.let { put("stop", it.toJson()) }
    }

    companion object {
        fun fromJson(o: JSONObject): BusFavorite? = runCatching {
            val r = o.optJSONObject("route")?.let { BusRoute.fromJson(it) }
            val s = o.optJSONObject("stop")?.let { BusStop.fromJson(it) }
            if (r == null && s == null) null else BusFavorite(r, s)
        }.getOrNull()

        fun listFromJson(s: String?): List<BusFavorite> = runCatching {
            val a = JSONArray(s ?: "[]")
            List(a.length()) { fromJson(a.getJSONObject(it)) }.filterNotNull()
        }.getOrDefault(emptyList())

        fun listToJson(list: List<BusFavorite>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
    }
}

/** 버스 색 (노선 종류마다 거리 표지와 비슷하게) */
object BusColors {
    const val DEFAULT = "#2F6FDB"
    const val BLUE = "#2F6FDB"
    const val GREEN = "#2EA043"
    const val RED = "#E5352B"
    const val YELLOW = "#E8A317"
    const val VILLAGE = "#5FA83A"
    const val PURPLE = "#8E5CC2"
    const val BROWN = "#8A6E4B"
    const val SKY = "#2B9AC8"

    /** 서울 노선 유형 번호 → (이름, 색) */
    fun seoul(type: String?): Pair<String, String> = when (type?.trim()) {
        "1" -> "공항" to BROWN
        "2" -> "마을" to VILLAGE
        "3" -> "간선" to BLUE
        "4" -> "지선" to GREEN
        "5" -> "순환" to YELLOW
        "6" -> "광역" to RED
        "7" -> "인천" to SKY
        "8" -> "경기" to GREEN
        else -> "" to BLUE
    }

    /** 경기 노선 유형 번호 → (이름, 색) */
    fun gyeonggi(code: String?, name: String? = null): Pair<String, String> {
        val c = code?.trim()?.toIntOrNull()
        val label = name?.takeIf { it.isNotBlank() }?.replace("시내버스", "")?.replace("형", "")?.trim()
        val color = when (c) {
            11, 14 -> RED
            12, 15 -> BLUE
            13, 21, 22, 23 -> GREEN
            16 -> YELLOW
            30 -> VILLAGE
            41, 42, 43 -> PURPLE
            51, 52, 53 -> BROWN
            else -> GREEN
        }
        val fallback = when (c) {
            11 -> "직행좌석"
            12 -> "좌석"
            13 -> "일반"
            14 -> "광역급행"
            15 -> "따복"
            16 -> "순환"
            in 21..23 -> "농어촌"
            30 -> "마을"
            in 41..43 -> "시외"
            in 51..53 -> "공항"
            else -> ""
        }
        return (label ?: fallback) to color
    }

    /** 이름으로 고르기 (전국 버스 정보는 유형을 글자로 줌) */
    fun byName(type: String?): Pair<String, String> {
        val t = type?.trim().orEmpty()
        val color = when {
            t.contains("광역") || t.contains("직행") || t.contains("급행") -> RED
            t.contains("좌석") -> BLUE
            t.contains("간선") -> BLUE
            t.contains("지선") -> GREEN
            t.contains("순환") -> YELLOW
            t.contains("마을") -> VILLAGE
            t.contains("공항") || t.contains("리무진") -> BROWN
            t.contains("시외") -> PURPLE
            else -> GREEN
        }
        return t.replace("버스", "").trim() to color
    }
}

/** 거리·좌표 계산 */
object BusGeo {
    private const val R = 6_371_000.0

    fun meters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * R * atan2(sqrt(a), sqrt(1 - a))
    }

    /**
     * 평면 좌표(GRS80 중부원점, 서울 정류장 자료의 posX/posY) → 위도·경도.
     * 서울 자료가 혹시 위경도 대신 평면 좌표만 줄 때를 대비한 것.
     */
    fun tmToWgs(x: Double, y: Double): Pair<Double, Double> {
        val a = 6378137.0
        val f = 1 / 298.257222101
        val e2 = f * (2 - f)
        val ep2 = e2 / (1 - e2)
        val k0 = 1.0
        val lat0 = Math.toRadians(38.0)
        val lon0 = Math.toRadians(127.0)
        val fe = 200_000.0
        val fn = 500_000.0
        fun mArc(phi: Double): Double {
            val e4 = e2 * e2
            val e6 = e4 * e2
            return a * ((1 - e2 / 4 - 3 * e4 / 64 - 5 * e6 / 256) * phi -
                (3 * e2 / 8 + 3 * e4 / 32 + 45 * e6 / 1024) * sin(2 * phi) +
                (15 * e4 / 256 + 45 * e6 / 1024) * sin(4 * phi) -
                (35 * e6 / 3072) * sin(6 * phi))
        }
        val m = mArc(lat0) + (y - fn) / k0
        val mu = m / (a * (1 - e2 / 4 - 3 * e2 * e2 / 64 - 5 * e2 * e2 * e2 / 256))
        val e1 = (1 - sqrt(1 - e2)) / (1 + sqrt(1 - e2))
        val phi1 = mu + (3 * e1 / 2 - 27 * e1 * e1 * e1 / 32) * sin(2 * mu) +
            (21 * e1 * e1 / 16 - 55 * e1 * e1 * e1 * e1 / 32) * sin(4 * mu) +
            (151 * e1 * e1 * e1 / 96) * sin(6 * mu) + (1097 * e1 * e1 * e1 * e1 / 512) * sin(8 * mu)
        val n1 = a / sqrt(1 - e2 * sin(phi1) * sin(phi1))
        val t1 = kotlin.math.tan(phi1) * kotlin.math.tan(phi1)
        val c1 = ep2 * cos(phi1) * cos(phi1)
        val r1 = a * (1 - e2) / Math.pow(1 - e2 * sin(phi1) * sin(phi1), 1.5)
        val d = (x - fe) / (n1 * k0)
        val lat = phi1 - (n1 * kotlin.math.tan(phi1) / r1) * (d * d / 2 -
            (5 + 3 * t1 + 10 * c1 - 4 * c1 * c1 - 9 * ep2) * d * d * d * d / 24 +
            (61 + 90 * t1 + 298 * c1 + 45 * t1 * t1 - 252 * ep2 - 3 * c1 * c1) * Math.pow(d, 6.0) / 720)
        val lon = lon0 + (d - (1 + 2 * t1 + c1) * d * d * d / 6 +
            (5 - 2 * c1 + 28 * t1 - 3 * c1 * c1 + 8 * ep2 + 24 * t1 * t1) * Math.pow(d, 5.0) / 120) / cos(phi1)
        return Math.toDegrees(lat) to Math.toDegrees(lon)
    }

    /** 위경도처럼 보이면 그대로, 평면 좌표처럼 크면 바꿔서. (위도, 경도) */
    fun latLng(x: Double?, y: Double?): Pair<Double, Double>? {
        if (x == null || y == null || x == 0.0 || y == 0.0) return null
        if (x in 124.0..132.0 && y in 33.0..39.5) return y to x
        if (y in 124.0..132.0 && x in 33.0..39.5) return x to y
        if (x > 1000 && y > 1000) return tmToWgs(x, y).takeIf { it.first in 33.0..39.5 && it.second in 124.0..132.0 }
        return null
    }
}
