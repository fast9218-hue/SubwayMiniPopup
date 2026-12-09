package com.example.subwayminipopup.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** 역에 들어오는 열차 하나 (서울시 실시간 지하철 도착정보) */
data class TrainArrival(
    /** 우리 노선 계열 키 ("2호선", "수인분당선" …) */
    val family: String,
    /** 상행/하행/내선/외선 */
    val updn: String,
    /** 종착역 (예: "성수") */
    val destination: String,
    /** 다음 정차역 = 방면 (예: "역삼") */
    val toward: String,
    /** 받았을 때 기준 남은 초 (0이면 정보 없음 → [message] 사용) */
    val seconds: Int,
    /** 원본 도착 문구 (예: "전역 도착", "[5]번째 전역 (양재)") */
    val message: String,
    /** 열차 현재 위치 역 */
    val location: String,
    /** 0 진입, 1 도착, 2 출발, 3 전역출발, 4 전역진입, 5 전역도착, 99 운행중 */
    val code: Int,
    /** 급행·ITX 등 (일반이면 null) */
    val kind: String?,
    val isLast: Boolean,
    val trainNo: String,
) {
    /** 지금 남은 초 (받은 뒤 흐른 시간만큼 줄임) */
    fun secondsLeft(fetchedAtMs: Long, nowMs: Long): Int =
        if (seconds <= 0) 0 else (seconds - ((nowMs - fetchedAtMs) / 1000).toInt()).coerceAtLeast(0)

    /** "N번째 전역"에서 N (없으면 null) */
    val stopsAway: Int? get() = Regex("\\[(\\d+)]번째").find(message)?.groupValues?.get(1)?.toIntOrNull()

    /** 정렬용: 대략 몇 초 뒤 오는지 */
    fun rank(fetchedAtMs: Long, nowMs: Long): Int {
        val left = secondsLeft(fetchedAtMs, nowMs)
        if (left > 0) return left
        return when (code) {
            0, 1 -> 0
            5 -> 60
            4 -> 90
            3 -> 120
            2 -> 100_000
            else -> (stopsAway ?: 20) * 120
        }
    }

    /** 사람이 읽는 도착 표시. 예: "2분 10초", "곧 도착", "전역 출발", "3정거장 전" */
    fun etaText(fetchedAtMs: Long, nowMs: Long): String {
        val left = secondsLeft(fetchedAtMs, nowMs)
        when (code) {
            0 -> return "곧 도착"
            1 -> return "도착"
            2 -> return "출발"
        }
        if (seconds > 0) {
            return when {
                left < 30 -> "곧 도착"
                left < 60 -> "1분 이내"
                left % 60 == 0 -> "${left / 60}분"
                else -> "${left / 60}분 ${left % 60}초"
            }
        }
        return when (code) {
            3 -> "전역 출발"
            4 -> "전역 진입"
            5 -> "전역 도착"
            else -> stopsAway?.let { "${it}정거장 전" } ?: message.ifBlank { "운행 중" }
        }
    }
}

sealed interface ArrivalResult {
    data class Ok(val trains: List<TrainArrival>, val fetchedAtMs: Long) : ArrivalResult
    data object NoKey : ArrivalResult
    data class Fail(val message: String) : ArrivalResult
}

/**
 * 서울시 열린데이터광장 '지하철 실시간 도착정보' (realtimeStationArrival).
 * - 인증키 필요 (무료, 하루 1,000회). 샘플 키로는 서울역만 조회됨
 * - 서울시 밖 역(인천·경기 대부분)과 인천1·2호선, 신림선, 김포골드, 의정부, 에버라인은 정보 없음
 * - 주소가 http 뿐이라 network_security_config에서 이 주소만 허용
 */
object ArrivalApi {
    private const val BASE = "http://swopenapi.seoul.go.kr/api/subway"

    private val LINE_BY_ID = mapOf(
        "1001" to "1호선", "1002" to "2호선", "1003" to "3호선", "1004" to "4호선", "1005" to "5호선",
        "1006" to "6호선", "1007" to "7호선", "1008" to "8호선", "1009" to "9호선",
        "1061" to "경의중앙선", "1063" to "경의중앙선", "1065" to "공항철도", "1067" to "경춘선",
        "1075" to "수인분당선", "1077" to "신분당선", "1081" to "경강선", "1092" to "우이신설선",
        "1093" to "서해선", "1032" to "GTX-A",
    )
    private val COVERED = LINE_BY_ID.values.toSet()

    /** 이 API에서 쓰는 역 이름이 다른 곳 (서울시 안내) */
    private val API_NAME = mapOf(
        "서울역" to "서울",
        "응암" to "응암순환(상선)",
        "공릉" to "공릉(서울산업대입구)",
        "남한산성입구" to "남한산성입구(성남법원, 검찰청)",
        "대모산입구" to "대모산",
        "천호" to "천호(풍납토성)",
        "몽촌토성" to "몽촌토성(평화의문)",
    )

    /** 이 노선 계열은 실시간 정보가 있나 */
    fun isCovered(family: String): Boolean = family in COVERED

    /** 역 묶음 → API에 물어볼 이름들 (보통 1개, 이수처럼 이름이 둘이면 2개) */
    fun apiNames(group: StationGroup): List<String> {
        val out = LinkedHashSet<String>()
        fun add(raw: String) {
            val base = raw.substringBefore("(").trim()
            out.add(API_NAME[base] ?: base)
        }
        add(group.name)
        group.stations.filter { isCovered(it.shortLine) }.forEach { add(it.name) }
        return out.toList()
    }

    /** 실제 요청 (느림 — 백그라운드에서 호출) */
    fun fetchBlocking(key: String, names: List<String>, nowMs: Long = System.currentTimeMillis()): ArrivalResult {
        if (key.isBlank()) return ArrivalResult.NoKey
        val all = ArrayList<TrainArrival>()
        var anyOk = false
        var lastError: String? = null
        for (name in names) {
            when (val r = request(key, name, nowMs)) {
                is ArrivalResult.Ok -> { anyOk = true; all.addAll(r.trains) }
                is ArrivalResult.Fail -> lastError = r.message
                ArrivalResult.NoKey -> return ArrivalResult.NoKey
            }
        }
        if (!anyOk) return ArrivalResult.Fail(lastError ?: "도착 정보를 받지 못했어요.")
        val dedup = all.distinctBy { "${it.family}|${it.trainNo}|${it.updn}" }
        return ArrivalResult.Ok(dedup, nowMs)
    }

    private fun request(key: String, name: String, nowMs: Long): ArrivalResult {
        val url = URL(
            "$BASE/${enc(key)}/json/realtimeStationArrival/0/60/${enc(name)}"
        )
        val conn = url.openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            parse(body, nowMs)
        } catch (e: java.io.IOException) {
            ArrivalResult.Fail("인터넷 연결을 확인해 주세요.")
        } catch (e: org.json.JSONException) {
            ArrivalResult.Fail("응답을 읽지 못했어요. 잠시 후 다시 시도해 주세요.")
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** 응답 해석 (성공·데이터 없음·오류) */
    fun parse(body: String, nowMs: Long): ArrivalResult {
        val json = JSONObject(body)
        val err = json.optJSONObject("errorMessage") ?: json
        val code = err.optString("code")
        val list = json.optJSONArray("realtimeArrivalList")
        if (list == null) {
            return when (code) {
                "INFO-200" -> ArrivalResult.Ok(emptyList(), nowMs)
                "INFO-100", "ERROR-300", "ERROR-290" -> ArrivalResult.Fail("인증키가 맞지 않아요. 인증키를 다시 확인해 주세요.")
                "ERROR-337" -> ArrivalResult.Fail("오늘 조회 한도(1,000회)를 다 썼어요. 내일 다시 볼 수 있어요.")
                else -> ArrivalResult.Fail(err.optString("message").ifBlank { "도착 정보를 받지 못했어요." })
            }
        }
        val trains = ArrayList<TrainArrival>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val family = LINE_BY_ID[str(o, "subwayId")] ?: continue
            val kind = str(o, "btrainSttus").takeIf { it.isNotEmpty() && it != "일반" }
            var lineNm = str(o, "trainLineNm").trim()
            if (kind != null) lineNm = lineNm.replace("($kind)", "").replace(" ($kind)", "").trim()
            val dest: String
            val toward: String
            if (" - " in lineNm) {
                dest = lineNm.substringBefore(" - ").trim().removeSuffix("행").trim()
                toward = lineNm.substringAfter(" - ").trim().removeSuffix("방면").trim()
            } else {
                dest = lineNm.removeSuffix("행").trim()
                toward = ""
            }
            val barvl = str(o, "barvlDt").toIntOrNull() ?: 0
            val delay = receiptDelaySec(str(o, "recptnDt"), nowMs)
            trains.add(
                TrainArrival(
                    family = family,
                    updn = str(o, "updnLine").trim(),
                    destination = dest.ifBlank { str(o, "bstatnNm").removeSuffix("행").trim() },
                    toward = toward,
                    seconds = if (barvl > 0) (barvl - delay).coerceAtLeast(1) else 0,
                    message = str(o, "arvlMsg2").trim(),
                    location = str(o, "arvlMsg3").trim(),
                    code = str(o, "arvlCd").toIntOrNull() ?: 99,
                    kind = kind,
                    isLast = str(o, "lstcarAt") == "1",
                    trainNo = str(o, "btrainNo"),
                )
            )
        }
        return ArrivalResult.Ok(trains, nowMs)
    }

    /** 값이 없거나 null이면 빈 글자 (안드로이드 org.json은 null을 "null"로 돌려줌) */
    private fun str(o: JSONObject, key: String): String {
        if (o.isNull(key)) return ""
        return o.optString(key).trim().takeIf { it != "null" }.orEmpty()
    }

    /** 정보가 만들어진 뒤 흐른 초 (최대 5분까지만 보정) */
    private fun receiptDelaySec(recptnDt: String, nowMs: Long): Int {
        if (recptnDt.length < 19) return 0
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).apply { timeZone = TimeZone.getTimeZone("Asia/Seoul") }
            val t = f.parse(recptnDt.substring(0, 19))?.time ?: return 0
            ((nowMs - t) / 1000).toInt().coerceIn(0, 300)
        } catch (_: Exception) {
            0
        }
    }
}

/** 같은 역을 여러 화면에서 동시에 물어도 25초 안에는 한 번만 요청 (하루 1,000회 한도 아끼기) */
object ArrivalStore {
    private val cache = HashMap<String, ArrivalResult.Ok>()

    suspend fun get(key: String, names: List<String>, force: Boolean = false, maxAgeMs: Long = 25_000): ArrivalResult {
        if (key.isBlank()) return ArrivalResult.NoKey
        val cacheKey = names.joinToString("|")
        val now = System.currentTimeMillis()
        if (!force) {
            synchronized(cache) { cache[cacheKey] }?.let { if (now - it.fetchedAtMs < maxAgeMs) return it }
        }
        val r = withContext(Dispatchers.IO) { ArrivalApi.fetchBlocking(key, names) }
        if (r is ArrivalResult.Ok) synchronized(cache) { cache[cacheKey] = r }
        return r
    }

    fun clear() = synchronized(cache) { cache.clear() }
}
