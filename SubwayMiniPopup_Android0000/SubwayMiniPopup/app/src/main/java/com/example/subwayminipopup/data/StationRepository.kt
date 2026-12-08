package com.example.subwayminipopup.data

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 역 데이터 저장소 (순수 Kotlin — 안드로이드 의존성 없음).
 * 앱에서는 [StationLoader]로 assets/stations.json을 읽어 생성합니다.
 */
class StationRepository(val stations: List<Station>) {

    val byId: Map<String, Station> = stations.associateBy { it.id }

    private val byLine: Map<String, List<Station>> =
        stations.groupBy { it.line }.mapValues { (_, v) -> v.sortedBy { it.seq } }

    private val byCleanName: Map<String, List<Station>> = stations.groupBy { it.cleanName }

    /** 이름별 그룹 (검색용) — 이름 순서는 데이터 순서를 따름 */
    private val groups: List<StationGroup> =
        byCleanName.map { (name, list) -> StationGroup(name, list.sortedBy { familyRank(it.shortLine) }) }

    private val chosungCache: Map<String, String> = groups.associate { it.name to chosung(it.name) }

    /** 호선 선택 칩 목록 (자동 제외) */
    val families: List<LineFamily> = stations
        .distinctBy { it.shortLine }
        .sortedBy { familyRank(it.shortLine) }
        .map { LineFamily(it.shortLine, familyLabel(it.shortLine), it.colorHex) }

    fun lineStations(line: String): List<Station> = byLine[line].orEmpty()

    fun isCircular(line: String): Boolean = line == CIRCULAR_LINE

    fun familyColor(family: String): String =
        families.firstOrNull { it.key == family }?.colorHex ?: "#64748B"

    /** 같은 이름의 다른 호선 역들 */
    fun sameNameStations(station: Station): List<Station> =
        byCleanName[station.cleanName].orEmpty().filter { it.id != station.id }

    /** 환승 가능한 다른 노선 계열 */
    fun transferFamilies(station: Station): List<String> =
        byCleanName[station.cleanName].orEmpty()
            .map { it.shortLine }
            .filter { it != station.shortLine }
            .distinct()
            .sortedBy { familyRank(it) }

    fun group(name: String): StationGroup? {
        val key = cleanName(name)
        val list = byCleanName[key] ?: return null
        return StationGroup(key, list.sortedBy { familyRank(it.shortLine) })
    }

    /** 같은 노선 위에서 [direction](+1: seq 증가, -1: 감소) 쪽으로 [steps]만큼 떨어진 역 */
    fun neighbor(station: Station, direction: Int, steps: Int = 1): Station? {
        if (direction == 0) return null
        val list = lineStations(station.line)
        val idx = list.indexOfFirst { it.id == station.id }
        if (idx < 0) return null
        val target = idx + direction * steps
        return if (isCircular(station.line)) {
            list[((target % list.size) + list.size) % list.size]
        } else {
            list.getOrNull(target)
        }
    }

    /** 노선 종점 (방면 표기용) */
    fun terminal(line: String, direction: Int): Station? {
        val list = lineStations(line)
        return if (direction > 0) list.lastOrNull() else list.firstOrNull()
    }

    /** 진행 방향 라벨. 예: "소요산 방면", 2호선은 "외선순환/내선순환" */
    fun directionLabel(line: String, direction: Int): String = when {
        direction == 0 -> ""
        isCircular(line) -> if (direction > 0) "외선순환" else "내선순환"
        else -> terminal(line, direction)?.let { "${it.cleanName} 방면" } ?: ""
    }

    /**
     * a → b 로 이동할 때의 방향(+1/-1). 같은 노선이 아니면 0.
     * 2호선은 짧은 쪽으로 도는 방향을 택합니다.
     */
    fun directionBetween(a: Station, b: Station): Int {
        if (a.line != b.line || a.seq == b.seq) return 0
        var diff = b.seq - a.seq
        if (isCircular(a.line)) {
            val size = lineStations(a.line).size
            if (abs(diff) > size / 2) diff = -diff
        }
        return if (diff > 0) 1 else -1
    }

    /** 현재 위치에서 가까운 역 (거리순). [family]를 주면 그 노선 계열만. */
    fun nearest(lat: Double, lng: Double, family: String? = null, limit: Int = 8): List<Pair<Station, Double>> {
        val pool = if (family.isNullOrBlank()) stations
        else stations.filter { it.shortLine == family || it.line == family }
        return pool.asSequence()
            .map { it to haversineMeters(lat, lng, it.lat, it.lng) }
            .sortedBy { it.second }
            .take(limit)
            .toList()
    }

    /**
     * 역 검색. 이름 일부, "역" 접미사, 괄호 속 별칭, 초성(ㄱㄴ)까지 지원.
     * 정확히 일치 → 앞부분 일치 → 포함 → 초성 순으로 정렬합니다.
     */
    fun search(query: String, limit: Int = 30): List<StationGroup> {
        val q0 = query.trim().replace(" ", "")
        if (q0.isEmpty()) return emptyList()
        val q = if (q0.length >= 2 && q0.endsWith("역") && q0 != "서울역") q0.dropLast(1) else q0
        val isChosungQuery = q.all { it in CHOSUNG_SET }
        val scored = ArrayList<Pair<StationGroup, Int>>()
        for (g in groups) {
            val name = g.name
            val full = g.stations.first().name
            val score = when {
                name == q || name == q0 -> 0
                name.startsWith(q) -> 1
                name.contains(q) -> 2
                full.contains(q) -> 3
                isChosungQuery && chosungCache[name]!!.startsWith(q) -> 4
                isChosungQuery && chosungCache[name]!!.contains(q) -> 5
                else -> -1
            }
            if (score >= 0) scored.add(g to score)
        }
        return scored
            .sortedWith(compareBy<Pair<StationGroup, Int>>({ it.second }, { it.first.name.length }, { it.first.name }))
            .take(limit)
            .map { it.first }
    }

    companion object {
        const val CIRCULAR_LINE = "2호선"
        const val EARTH_RADIUS_M = 6_371_000.0

        private val FAMILY_ORDER = listOf(
            "1호선", "2호선", "3호선", "4호선", "5호선", "6호선", "7호선", "8호선", "9호선", "인천1", "인천2",
        )

        fun familyRank(family: String): Int = FAMILY_ORDER.indexOf(family).let { if (it < 0) 100 else it }

        fun familyLabel(family: String): String = family

        /** 칩/배지에 쓰는 짧은 표기. "2호선" → "2", "인천1" → "인1" */
        fun familyShortLabel(family: String): String = when {
            family.endsWith("호선") && family.length <= 4 -> family.removeSuffix("호선")
            family.startsWith("인천") -> "인" + family.removePrefix("인천").removeSuffix("호선")
            else -> family.take(2)
        }

        fun cleanName(name: String): String = name.substringBefore("(").trim()

        fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
            return EARTH_RADIUS_M * 2 * atan2(sqrt(a), sqrt(1 - a))
        }

        fun distance(a: Station, b: Station): Double = haversineMeters(a.lat, a.lng, b.lat, b.lng)

        fun bearingDegrees(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dl = Math.toRadians(lng2 - lng1)
            val y = sin(dl) * cos(p2)
            val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }

        fun angleDiffDegrees(a: Double, b: Double): Double {
            val d = abs(a - b) % 360.0
            return if (d > 180.0) 360.0 - d else d
        }

        private const val CHOSUNG = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
        private val CHOSUNG_SET = CHOSUNG.toSet()

        /** "강남" → "ㄱㄴ" (한글 이외 문자는 그대로) */
        fun chosung(text: String): String = buildString {
            for (c in text) {
                if (c in '가'..'힣') append(CHOSUNG[(c.code - 0xAC00) / 588]) else append(c)
            }
        }
    }
}
