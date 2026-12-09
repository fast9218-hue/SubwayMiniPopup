package com.example.subwayminipopup.data

import android.content.Context
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/** 빠른 하차: 계단·엘리베이터와 가장 가까운 문 ("칸-문") */
data class QuickExit(val stairs: List<String>, val elevators: List<String>) {
    /** 두 줄: "계단 2-3 · 4-2 · 7-2" / "엘리베이터 3-4" (문 번호가 줄 끝에서 잘리지 않게 줄을 나눔) */
    fun text(maxStairs: Int = 3): String = buildList {
        if (stairs.isNotEmpty()) add("계단 " + stairs.take(maxStairs).joinToString(" · "))
        if (elevators.isNotEmpty()) add("엘리베이터 " + elevators.take(2).joinToString(" · "))
    }.joinToString("\n")

    /** 좁은 자리용: "계단 2-3·4-2 / 엘베 3-4" */
    fun short(): String = buildList {
        if (stairs.isNotEmpty()) add("계단 " + stairs.take(2).joinToString("·"))
        if (elevators.isNotEmpty()) add("엘베 " + elevators.first())
    }.joinToString(" / ")

    /** 음성용: "2다시3번 문" */
    fun spoken(): String {
        val s = stairs.firstOrNull()?.let { "계단은 ${it.replace("-", "다시")}번 문" }
        val e = elevators.firstOrNull()?.let { "엘리베이터는 ${it.replace("-", "다시")}번 문" }
        return listOfNotNull(s, e).joinToString(", ")
    }
}

enum class DayKind(val label: String) { WEEKDAY("평일"), SATURDAY("토요일"), HOLIDAY("일요일·공휴일") }

/**
 * 앱에 넣어 둔 추가 자료 (서울교통공사 공공데이터, 1~9호선)
 * - quick_exit.json: 역 번호 → 방향(+/-) → 계단·엘리베이터 가까운 문
 * - last_trains.json: 역 번호 → 방향(+/-) → [평일, 토요일, 휴일] 마지막 열차 시각
 * 방향 +/-는 앱 노선 순서 기준(+1: seq 증가 쪽)이고, 그 방향으로 '가는' 열차 기준입니다.
 */
object TripExtras {
    @Volatile
    private var quick: Map<String, Map<Int, QuickExit>> = emptyMap()

    @Volatile
    private var last: Map<String, Map<Int, List<String?>>> = emptyMap()

    @Volatile
    var loaded = false
        private set

    fun init(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val q = runCatching { context.assets.open("quick_exit.json").bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrNull()
            val l = runCatching { context.assets.open("last_trains.json").bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrNull()
            loadFrom(q, l)
        }
    }

    /** 시험·앱 공용: JSON 글자에서 읽기 */
    fun loadFrom(quickJson: String?, lastJson: String?) {
        quick = runCatching { parseQuick(quickJson) }.getOrDefault(emptyMap())
        last = runCatching { parseLast(lastJson) }.getOrDefault(emptyMap())
        loaded = true
    }

    fun quickExit(stationId: String, dir: Int): QuickExit? = quick[stationId]?.get(sign(dir))

    /** 그 역에서 [dir] 방향으로 가는 마지막 열차 "HH:MM" */
    fun lastTrain(stationId: String, dir: Int, day: DayKind): String? =
        last[stationId]?.get(sign(dir))?.getOrNull(day.ordinal)

    fun hasLastTrain(stationId: String): Boolean = last.containsKey(stationId)

    private fun sign(d: Int) = if (d > 0) 1 else -1

    private fun parseQuick(text: String?): Map<String, Map<Int, QuickExit>> {
        if (text.isNullOrBlank()) return emptyMap()
        val root = JSONObject(text)
        val out = HashMap<String, Map<Int, QuickExit>>(root.length() * 2)
        for (id in root.keys()) {
            val o = root.getJSONObject(id)
            val m = HashMap<Int, QuickExit>(2)
            for (k in o.keys()) {
                val e = o.getJSONObject(k)
                m[if (k == "+") 1 else -1] = QuickExit(e.optJSONArray("s").strings(), e.optJSONArray("e").strings())
            }
            out[id] = m
        }
        return out
    }

    private fun parseLast(text: String?): Map<String, Map<Int, List<String?>>> {
        if (text.isNullOrBlank()) return emptyMap()
        val root = JSONObject(text)
        val out = HashMap<String, Map<Int, List<String?>>>(root.length() * 2)
        for (id in root.keys()) {
            val o = root.getJSONObject(id)
            val m = HashMap<Int, List<String?>>(2)
            for (k in o.keys()) {
                val a = o.getJSONArray(k)
                m[if (k == "+") 1 else -1] = (0 until a.length()).map { i ->
                    if (a.isNull(i)) null else a.optString(i).takeIf { it.length == 5 && it[2] == ':' }
                }
            }
            out[id] = m
        }
        return out
    }

    private fun org.json.JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { i -> optString(i).takeIf { it.isNotBlank() && it != "null" } }
}

/**
 * 운행일 계산. 새벽 4시 전은 전날 운행으로 봅니다 (00:30 막차는 전날 시간표).
 * 휴일 시간표: 일요일·공휴일. 음력 명절은 정해진 해만 넣어 두었어요.
 */
object ServiceDay {
    const val DAY_START_HOUR = 4
    val ZONE: TimeZone = TimeZone.getTimeZone("Asia/Seoul")

    /** 매년 같은 날 공휴일 (노동절·제헌절은 2026년부터 공휴일) */
    private val FIXED = setOf("01-01", "03-01", "05-01", "05-05", "06-06", "07-17", "08-15", "10-03", "10-09", "12-25")

    /** 해마다 다른 공휴일·대체공휴일 (우주항공청 월력요항 기준) */
    private val DATED = setOf(
        "2026-12-25",
        "2027-02-06", "2027-02-07", "2027-02-08", "2027-02-09", "2027-05-03", "2027-05-13", "2027-07-19",
        "2027-08-16", "2027-09-14", "2027-09-15", "2027-09-16", "2027-10-04", "2027-10-11", "2027-12-27",
    )

    fun calendar(nowMs: Long): Calendar = Calendar.getInstance(ZONE).apply { timeInMillis = nowMs }

    /** 지금 시각이 속한 운행일의 날짜 */
    fun serviceDate(nowMs: Long): Calendar = calendar(nowMs).apply {
        if (get(Calendar.HOUR_OF_DAY) < DAY_START_HOUR) add(Calendar.DAY_OF_MONTH, -1)
    }

    fun dayKind(nowMs: Long): DayKind {
        val c = serviceDate(nowMs)
        val md = String.format(java.util.Locale.US, "%02d-%02d", c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
        val ymd = "${c.get(Calendar.YEAR)}-$md"
        return when {
            c.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY || md in FIXED || ymd in DATED -> DayKind.HOLIDAY
            c.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY -> DayKind.SATURDAY
            else -> DayKind.WEEKDAY
        }
    }

    /** 운행일 기준 분 (자정 넘은 새벽은 24시 이후로) */
    fun nowMinutes(nowMs: Long): Int {
        val c = calendar(nowMs)
        val h = c.get(Calendar.HOUR_OF_DAY)
        return (if (h < DAY_START_HOUR) h + 24 else h) * 60 + c.get(Calendar.MINUTE)
    }

    fun toMinutes(hhmm: String): Int? {
        val h = hhmm.substringBefore(':').toIntOrNull() ?: return null
        val m = hhmm.substringAfter(':').toIntOrNull() ?: return null
        return (if (h < DAY_START_HOUR) h + 24 else h) * 60 + m
    }

    fun format(minutes: Int): String {
        val m = ((minutes % 1440) + 1440) % 1440
        return String.format(java.util.Locale.US, "%02d:%02d", m / 60, m % 60)
    }
}
