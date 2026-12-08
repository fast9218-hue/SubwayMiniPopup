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
 *
 * 노선 항목(line)은 모두 일직선이고, 같은 계열(shortLine)의 여러 항목이 갈래를 나눠 맡습니다.
 * - 1호선: 경인(인천~연천) / 경부(신창~연천) / 광명 / 서동탄
 * - 2호선: 순환 본선 / 성수지선 / 신정지선
 * - 5호선: 하남검단산행 / 마천행, 경의중앙선: 지평행 / 서울역행, 경춘선: 청량리발 / 광운대발
 * - 6호선 응암순환: 한 방향으로만 도는 구간이라 본선 끝과 '같은 열차로 이어짐'으로 연결
 * - GTX-A: 서울역~수서가 아직 안 이어져 두 항목
 */
class StationRepository(val stations: List<Station>) {

    val byId: Map<String, Station> = stations.associateBy { it.id }

    private val byLine: Map<String, List<Station>> =
        stations.groupBy { it.line }.mapValues { (_, v) -> v.sortedBy { it.seq } }

    private val indexInLine: Map<String, Int> = HashMap<String, Int>(stations.size * 2).apply {
        byLine.values.forEach { list -> list.forEachIndexed { i, s -> put(s.id, i) } }
    }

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

    // ───── 노선 끝에서 같은 열차로 이어지는 곳 (환승 아님) ─────
    private val continuationForward = HashMap<Pair<String, Int>, Pair<Station, Int>>()
    private val continuationBackward = HashMap<Pair<String, Int>, Pair<Station, Int>>()

    /** 같은 열차로 이어지는 구간 (출발역 → 도착역). 경로 탐색용 */
    val continuations: List<Pair<Station, Station>>

    init {
        val list = ArrayList<Pair<Station, Station>>()
        for (c in CONTINUATIONS) {
            val from = byLine[c.fromLine]?.firstOrNull { it.name == c.fromName } ?: continue
            val to = byLine[c.toLine]?.firstOrNull { it.name == c.toName } ?: continue
            continuationForward[from.id to c.fromDir] = to to c.toDir
            continuationBackward[to.id to -c.toDir] = from to -c.fromDir
            list.add(from to to)
        }
        continuations = list
    }

    fun lineStations(line: String): List<Station> = byLine[line].orEmpty()

    fun isCircular(line: String): Boolean = line == CIRCULAR_LINE

    /** 한 방향으로만 다니는 노선 항목 (6호선 응암순환) */
    fun isOneWay(line: String): Boolean = line in ONE_WAY_LABELS

    fun familyColor(family: String): String =
        families.firstOrNull { it.key == family }?.colorHex ?: "#64748B"

    /** 같은 이름의 다른 노선 역들 (걸어서 갈아탈 수 있는 거리만) */
    fun sameNameStations(station: Station): List<Station> =
        byCleanName[station.cleanName].orEmpty().filter { it.id != station.id && isTransferDistance(station, it) }

    /** 환승 가능한 다른 노선 계열 */
    fun transferFamilies(station: Station): List<String> =
        byCleanName[station.cleanName].orEmpty()
            .filter { isTransferDistance(station, it) }
            .map { it.shortLine }
            .filter { it != station.shortLine }
            .distinct()
            .sortedBy { familyRank(it) }

    fun group(name: String): StationGroup? {
        val key = cleanName(name)
        val list = byCleanName[key] ?: return null
        return StationGroup(key, list.sortedBy { familyRank(it.shortLine) })
    }

    /**
     * 한 정거장 진행: (다음 역, 그 역 노선 기준 방향).
     * 노선 끝에서 같은 열차로 다른 노선 항목에 이어지면 그쪽으로 넘어갑니다 (6호선 응암 ↔ 응암순환).
     */
    fun step(station: Station, direction: Int): Pair<Station, Int>? {
        if (direction == 0) return null
        val list = lineStations(station.line)
        val idx = indexInLine[station.id] ?: return null
        val target = idx + direction
        if (isCircular(station.line)) return list[((target % list.size) + list.size) % list.size] to direction
        list.getOrNull(target)?.let { return it to direction }
        val key = station.id to direction
        return continuationForward[key] ?: continuationBackward[key]
    }

    /** [direction](+1: seq 증가, -1: 감소) 쪽으로 [steps]만큼 떨어진 역 */
    fun neighbor(station: Station, direction: Int, steps: Int = 1): Station? {
        var s = station
        var d = direction
        repeat(steps) {
            val (n, nd) = step(s, d) ?: return null
            s = n
            d = nd
        }
        return s
    }

    /** 노선 종점 (방면 표기용) */
    fun terminal(line: String, direction: Int): Station? {
        val list = lineStations(line)
        return if (direction > 0) list.lastOrNull() else list.firstOrNull()
    }

    /** 진행 방향 라벨. 예: "소요산 방면", 2호선은 "외선순환/내선순환", 6호선 응암 쪽은 "응암순환" */
    fun directionLabel(line: String, direction: Int): String {
        if (direction == 0) return ""
        if (isCircular(line)) return if (direction > 0) "외선순환" else "내선순환"
        ONE_WAY_LABELS[line]?.let { return it }
        val end = terminal(line, direction) ?: return ""
        continuationForward[end.id to direction]?.let { (to, d) ->
            if (to.line != line) return directionLabel(to.line, d)
        }
        return "${end.cleanName} 방면"
    }

    /**
     * a → b 로 이동할 때의 방향(+1/-1). 같은 노선이 아니면 0.
     * 2호선은 짧은 쪽으로 도는 방향, 한 방향 노선은 항상 +1.
     */
    fun directionBetween(a: Station, b: Station): Int {
        if (a.line != b.line || a.id == b.id) return 0
        if (isOneWay(a.line)) return 1
        var diff = b.seq - a.seq
        if (isCircular(a.line)) {
            val size = lineStations(a.line).size
            if (abs(diff) > size / 2) diff = -diff
        }
        return if (diff > 0) 1 else if (diff < 0) -1 else 0
    }

    /** 바로 옆 역 b로 가는 방향 (a 노선 기준). 노선 끝에서 이어지는 열차도 포함 */
    fun directionAlong(a: Station, b: Station): Int {
        if (a.line == b.line) return directionBetween(a, b)
        for (d in DIRS) if (step(a, d)?.first?.id == b.id) return d
        return 0
    }

    /** a에서 출발해 [maxSteps] 정거장 안에 b에 닿으면, b에 도착했을 때의 방향 (b 노선 기준) */
    fun travelDirection(a: Station, b: Station, maxSteps: Int = 4): Int {
        if (a.line == b.line) return directionBetween(a, b)
        for (d0 in DIRS) {
            var s = a
            var d = d0
            for (i in 0 until maxSteps) {
                val (n, nd) = step(s, d) ?: break
                if (n.id == b.id) return nd
                s = n
                d = nd
            }
        }
        return 0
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
            val score = when {
                name == q || name == q0 -> 0
                name.startsWith(q) -> 1
                name.contains(q) -> 2
                g.stations.any { it.name.contains(q) } -> 3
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
        /** 같은 이름이라도 이보다 멀면 환승으로 보지 않음 (서울역 공항철도↔4호선이 약 510m) */
        const val MAX_TRANSFER_M = 1_000.0

        private val DIRS = intArrayOf(1, -1)

        /** 한 방향 노선 → 방면 표기 */
        private val ONE_WAY_LABELS = mapOf("6호선(응암순환)" to "응암순환")

        private class Continuation(
            val fromLine: String, val fromName: String, val fromDir: Int,
            val toLine: String, val toName: String, val toDir: Int,
        )

        /** 같은 열차로 이어지는 곳: 6호선 새절→응암→역촌…구산→응암→새절 */
        private val CONTINUATIONS = listOf(
            Continuation("6호선", "응암", -1, "6호선(응암순환)", "역촌", 1),
            Continuation("6호선(응암순환)", "구산", 1, "6호선", "응암", 1),
        )

        /** 역 이름이 서로 달라도 같은 환승역 (4호선 총신대입구(이수) = 7호선 이수) */
        private val NAME_ALIASES = mapOf("총신대입구" to "이수")

        private val FAMILY_ORDER = listOf(
            "1호선", "2호선", "3호선", "4호선", "5호선", "6호선", "7호선", "8호선", "9호선", "인천1", "인천2",
            "수인분당선", "신분당선", "경의중앙선", "공항철도", "경춘선", "서해선", "경강선", "GTX-A",
            "우이신설선", "신림선", "김포골드", "의정부경전철", "에버라인",
        )

        private val SHORT_LABELS = mapOf(
            "수인분당선" to "수인", "신분당선" to "신분", "경의중앙선" to "경의", "공항철도" to "공항",
            "경춘선" to "경춘", "서해선" to "서해", "경강선" to "경강", "GTX-A" to "GTX",
            "우이신설선" to "우이", "신림선" to "신림", "김포골드" to "김포", "의정부경전철" to "의정",
            "에버라인" to "에버",
        )

        fun familyRank(family: String): Int = FAMILY_ORDER.indexOf(family).let { if (it < 0) 100 else it }

        fun familyLabel(family: String): String = family

        /** 칩/배지에 쓰는 짧은 표기. "2호선" → "2", "인천1" → "인1", "수인분당선" → "수인" */
        fun familyShortLabel(family: String): String = when {
            family.endsWith("호선") && family.length <= 4 -> family.removeSuffix("호선")
            family.startsWith("인천") -> "인" + family.removePrefix("인천").removeSuffix("호선")
            else -> SHORT_LABELS[family] ?: family.take(2)
        }

        /**
         * 같은 역을 묶는 이름.
         * - 괄호 속 부역명은 뗌: "불암산(당고개)" → "불암산"
         * - 괄호 속이 노선 이름이면 남김(다른 지역의 같은 이름 역 구분): "양평(경의중앙선)"
         * - 이름이 다른 같은 환승역은 하나로: "총신대입구(이수)" → "이수"
         */
        fun cleanName(name: String): String {
            val open = name.indexOf('(')
            val key = if (open < 0) name.trim() else {
                val base = name.substring(0, open).trim()
                val inner = name.substring(open + 1).substringBefore(')').trim()
                if (inner.endsWith("선")) "$base($inner)" else base
            }
            return NAME_ALIASES[key] ?: key
        }

        fun isTransferDistance(a: Station, b: Station): Boolean = distance(a, b) <= MAX_TRANSFER_M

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
