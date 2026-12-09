package com.example.subwayminipopup.bus

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/** 여러 지역에 같이 물어본 결과. 일부 지역만 실패해도 받은 것은 보여줌 */
data class BusResult<T>(val items: List<T>, val errors: List<String> = emptyList()) {
    val failedAll: Boolean get() = items.isEmpty() && errors.isNotEmpty()
}

/** 응답 한 번 */
data class HttpReply(val code: Int, val body: String)

/** 공공데이터 응답(XML) → 줄 목록 + 오류 */
internal object BusXml {
    class Parsed(val rows: List<Map<String, String>>, val error: String?, val errorCode: String?)

    private val HEADER_TAGS = setOf("msgHeader", "comMsgHeader", "header", "cmmMsgHeader")
    private val OK_CODES = setOf("0", "00", "000", "4", "03", "04")

    fun parse(body: String): Parsed {
        val text = body.trim().removePrefix("﻿")
        if (!text.startsWith("<")) {
            // 공공데이터포털 관문이 글자나 JSON으로 오류를 줄 때
            val code = Regex("\"(?:resultCode|returnReasonCode|code)\"\\s*:\\s*\"?([A-Za-z0-9_]+)").find(text)?.groupValues?.get(1)
            val msg = Regex("\"(?:resultMsg|returnAuthMsg|message|errMsg)\"\\s*:\\s*\"([^\"]+)").find(text)?.groupValues?.get(1)
            return Parsed(emptyList(), msg ?: text.take(80).ifBlank { "빈 응답" }, code)
        }
        val doc = try {
            val f = DocumentBuilderFactory.newInstance()
            runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { f.isExpandEntityReferences = false }
            f.newDocumentBuilder().parse(InputSource(StringReader(text)))
        } catch (e: Exception) {
            return Parsed(emptyList(), "응답을 읽지 못했어요", null)
        }
        val rows = ArrayList<Map<String, String>>()
        var code: String? = null
        var msg: String? = null

        fun leafText(e: Element): String = e.textContent?.trim().orEmpty()

        fun walk(e: Element) {
            val kids = ArrayList<Element>()
            var n = e.firstChild
            while (n != null) {
                if (n.nodeType == Node.ELEMENT_NODE) kids += n as Element
                n = n.nextSibling
            }
            if (kids.isEmpty()) {
                when (e.tagName) {
                    "headerCd", "resultCode", "returnReasonCode" -> if (code == null || code in OK_CODES) code = leafText(e)
                    "headerMsg", "resultMessage", "resultMsg", "returnAuthMsg", "errMsg" ->
                        if (msg == null || leafText(e).length > (msg?.length ?: 0)) msg = leafText(e)
                }
                return
            }
            val allLeaves = kids.all { k -> var c = k.firstChild; var leaf = true; while (c != null) { if (c.nodeType == Node.ELEMENT_NODE) { leaf = false; break }; c = c.nextSibling }; leaf }
            if (allLeaves && kids.size >= 2 && e.tagName !in HEADER_TAGS) {
                val m = HashMap<String, String>()
                for (k in kids) m[k.tagName] = leafText(k)
                rows += m
                return
            }
            kids.forEach { walk(it) }
        }
        walk(doc.documentElement)
        val bad = code != null && code !in OK_CODES
        return Parsed(rows, if (bad) (msg ?: "오류 ($code)") else null, code)
    }
}

/**
 * 수도권 버스 정보 (공공데이터포털 인증키 하나로).
 * - 서울: 서울특별시 노선정보조회 · 정류소정보조회 (도착 정보도 정류소정보조회에 있음)
 * - 경기: 경기도 버스노선 조회 · 정류소 조회 · 버스도착정보 조회
 * - 인천: 국토교통부(TAGO) 버스노선정보 · 버스정류소정보 · 버스도착정보
 */
class BusApi(
    rawKey: String,
    private val http: (String) -> HttpReply = ::httpGet,
) {
    private val key: String = rawKey.trim()
    val hasKey: Boolean get() = key.isNotEmpty()

    private val keyParam: String
        get() = if (key.contains('%')) key else URLEncoder.encode(key, "UTF-8")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private class Fail(val text: String) : Exception(text)

    /** 부르고 줄 목록 받기. 실패하면 사람이 읽을 이유와 함께 예외 */
    private fun call(region: BusRegion, what: String, url: String): List<Map<String, String>> {
        val reply = try {
            http(url)
        } catch (e: Exception) {
            throw Fail("${region.label} $what: 인터넷 연결을 확인해 주세요")
        }
        if (reply.code == 401 || reply.code == 403) throw Fail(registerHint(region, what))
        if (reply.code == 429) throw Fail("${region.label} $what: 오늘 조회 한도를 다 썼어요")
        if (reply.code >= 500) throw Fail("${region.label} $what: 정보 제공처가 잠시 응답하지 않아요")
        val p = BusXml.parse(reply.body)
        val err = p.error
        if (err != null) {
            val e = err.uppercase()
            throw Fail(
                when {
                    e.contains("NOT_REGISTERED") || e.contains("UNREGISTERED") || e.contains("SERVICE_KEY") ||
                        err.contains("등록되지 않은") || err.contains("인증") || p.errorCode == "30" || p.errorCode == "7" ->
                        registerHint(region, what)
                    e.contains("LIMITED") || p.errorCode == "22" || err.contains("초과") ->
                        "${region.label} $what: 오늘 조회 한도를 다 썼어요"
                    else -> "${region.label} $what: $err"
                }
            )
        }
        return p.rows
    }

    private fun registerHint(region: BusRegion, what: String): String =
        "${region.label} $what: 인증키가 맞지 않거나, 공공데이터포털에서 '${serviceName(region, what)}' 활용 신청이 안 됐어요"

    private fun serviceName(region: BusRegion, what: String): String = when (region) {
        BusRegion.SEOUL -> if (what == "노선") "서울특별시_노선정보조회 서비스" else "서울특별시_정류소정보조회 서비스"
        BusRegion.GYEONGGI -> when (what) {
            "노선", "노선 정류장" -> "경기도_버스노선 조회"
            "도착" -> "경기도_버스도착정보 조회"
            else -> "경기도_정류소 조회"
        }
        BusRegion.INCHEON -> when (what) {
            "노선", "노선 정류장" -> "국토교통부_(TAGO)_버스노선정보"
            "도착" -> "국토교통부_(TAGO)_버스도착정보"
            else -> "국토교통부_(TAGO)_버스정류소정보"
        }
    }

    private fun Map<String, String>.s(vararg keys: String): String? {
        for (k in keys) {
            val v = this[k] ?: entries.firstOrNull { it.key.equals(k, ignoreCase = true) }?.value
            if (!v.isNullOrBlank() && v != "null") return v.trim()
        }
        return null
    }

    private fun Map<String, String>.d(vararg keys: String): Double? = s(*keys)?.toDoubleOrNull()

    // ───────────────────────── 인천(전국 버스 정보) 도시 코드 ─────────────────────────

    private fun incheonCity(): String {
        cachedIncheon?.let { return it }
        val rows = runCatching { call(BusRegion.INCHEON, "노선", "$TAGO/BusRouteInfoInqireService/getCtyCodeList?serviceKey=$keyParam&_type=xml") }
            .getOrNull().orEmpty()
        val code = rows.firstOrNull { it.s("cityname", "cityName")?.contains("인천") == true }?.s("citycode", "cityCode") ?: "23"
        cachedIncheon = code
        return code
    }

    // ───────────────────────── 노선 찾기 ─────────────────────────

    suspend fun searchRoutes(query: String): BusResult<BusRoute> = gather(
        { seoulRoutes(query) }, { gyeonggiRoutes(query) }, { incheonRoutes(query) },
    ) { all ->
        // 경기 시스템에 들어 있는 서울·인천 노선은 그 지역 것이 있으면 뺌
        val seen = HashSet<String>()
        val out = ArrayList<BusRoute>()
        for (r in all) {
            if (r.region == BusRegion.GYEONGGI && r.area in setOf("서울", "인천") &&
                all.any { it.region != BusRegion.GYEONGGI && it.name == r.name }
            ) continue
            if (seen.add(r.key)) out += r
        }
        val q = query.replace(" ", "")
        out.sortedWith(
            compareBy<BusRoute> { if (it.name.equals(q, ignoreCase = true)) 0 else if (it.name.startsWith(q, ignoreCase = true)) 1 else 2 }
                .thenBy { it.name.length }.thenBy { it.name }.thenBy { it.region.ordinal }
        )
    }

    private fun seoulRoutes(q: String): List<BusRoute> =
        call(BusRegion.SEOUL, "노선", "$SEOUL/busRouteInfo/getBusRouteList?serviceKey=$keyParam&strSrch=${enc(q)}").mapNotNull { r ->
            val id = r.s("busRouteId") ?: return@mapNotNull null
            val (type, color) = BusColors.seoul(r.s("routeType"))
            BusRoute(BusRegion.SEOUL, id, r.s("busRouteNm", "busRouteAbrv") ?: return@mapNotNull null, type, color,
                r.s("stStationNm"), r.s("edStationNm"), "서울")
        }

    private fun gyeonggiRoutes(q: String): List<BusRoute> =
        call(BusRegion.GYEONGGI, "노선", "$GBIS/busrouteservice/v2/getBusRouteListv2?serviceKey=$keyParam&keyword=${enc(q)}&format=xml").mapNotNull { r ->
            val id = r.s("routeId") ?: return@mapNotNull null
            val (type, color) = BusColors.gyeonggi(r.s("routeTypeCd"), r.s("routeTypeName"))
            val area = when (r.s("districtCd")) {
                "1" -> "서울"
                "3" -> "인천"
                else -> r.s("regionName")?.split(",")?.firstOrNull()?.trim()
            }
            BusRoute(BusRegion.GYEONGGI, id, r.s("routeName") ?: return@mapNotNull null, type, color,
                r.s("startStationName", "stStaNm"), r.s("endStationName", "edStaNm"), area)
        }

    private fun incheonRoutes(q: String): List<BusRoute> {
        val city = incheonCity()
        return call(BusRegion.INCHEON, "노선",
            "$TAGO/BusRouteInfoInqireService/getRouteNoList?serviceKey=$keyParam&cityCode=$city&routeNo=${enc(q)}&numOfRows=60&pageNo=1&_type=xml",
        ).mapNotNull { r ->
            val id = r.s("routeid", "routeId") ?: return@mapNotNull null
            val (type, color) = BusColors.byName(r.s("routetp", "routeTp"))
            BusRoute(BusRegion.INCHEON, id, r.s("routeno", "routeNo") ?: return@mapNotNull null, type, color,
                r.s("startnodenm", "startNodeNm"), r.s("endnodenm", "endNodeNm"), "인천")
        }
    }

    // ───────────────────────── 노선의 정류장 ─────────────────────────

    suspend fun routeStops(route: BusRoute): BusResult<BusStop> = withContext(Dispatchers.IO) {
        try {
            val stops = when (route.region) {
                BusRegion.SEOUL -> seoulRouteStops(route)
                BusRegion.GYEONGGI -> gyeonggiRouteStops(route)
                BusRegion.INCHEON -> incheonRouteStops(route)
            }
            BusResult(stops)
        } catch (e: Fail) {
            BusResult(emptyList(), listOf(e.text))
        } catch (e: Exception) {
            BusResult(emptyList(), listOf("${route.region.label} 노선 정류장: 정보를 받지 못했어요"))
        }
    }

    private fun seoulRouteStops(route: BusRoute): List<BusStop> =
        call(BusRegion.SEOUL, "노선", "$SEOUL/busRouteInfo/getStaionByRoute?serviceKey=$keyParam&busRouteId=${enc(route.id)}")
            .mapNotNull { r ->
                val (lat, lng) = BusGeo.latLng(r.d("gpsX"), r.d("gpsY")) ?: BusGeo.latLng(r.d("posX"), r.d("posY")) ?: return@mapNotNull null
                BusStop(
                    BusRegion.SEOUL, r.s("station", "stationId") ?: return@mapNotNull null,
                    r.s("arsId", "stationNo")?.takeIf { it != "0" && it != " " },
                    r.s("stationNm") ?: return@mapNotNull null, lat, lng,
                    seq = r.s("seq")?.toIntOrNull() ?: 0,
                    turn = r.s("transYn") == "Y",
                    toward = r.s("direction")?.let { "$it 방면" },
                )
            }.sortedBy { it.seq }

    private fun gyeonggiRouteStops(route: BusRoute): List<BusStop> =
        call(BusRegion.GYEONGGI, "노선 정류장", "$GBIS/busrouteservice/v2/getBusRouteStationListv2?serviceKey=$keyParam&routeId=${enc(route.id)}&format=xml")
            .mapNotNull { r ->
                val (lat, lng) = BusGeo.latLng(r.d("x"), r.d("y")) ?: return@mapNotNull null
                BusStop(
                    BusRegion.GYEONGGI, r.s("stationId") ?: return@mapNotNull null, r.s("mobileNo"),
                    r.s("stationName") ?: return@mapNotNull null, lat, lng,
                    seq = r.s("stationSeq")?.toIntOrNull() ?: 0,
                    turn = r.s("turnYn") == "Y",
                )
            }.sortedBy { it.seq }

    private fun incheonRouteStops(route: BusRoute): List<BusStop> {
        val city = incheonCity()
        val rows = call(BusRegion.INCHEON, "노선 정류장",
            "$TAGO/BusRouteInfoInqireService/getRouteAcctoThrghSttnList?serviceKey=$keyParam&cityCode=$city&routeId=${enc(route.id)}&numOfRows=500&pageNo=1&_type=xml",
        )
        val list = rows.mapNotNull { r ->
            val lat = r.d("gpslati", "gpsLati") ?: return@mapNotNull null
            val lng = r.d("gpslong", "gpsLong") ?: return@mapNotNull null
            BusStop(
                BusRegion.INCHEON, r.s("nodeid", "nodeId") ?: return@mapNotNull null, r.s("nodeno", "nodeNo"),
                r.s("nodenm", "nodeNm") ?: return@mapNotNull null, lat, lng,
                seq = r.s("nodeord", "nodeOrd")?.toIntOrNull() ?: 0,
                toward = null, cityCode = city,
            ) to r.s("updowncd", "upDownCd")
        }.sortedBy { it.first.seq }
        // 상행→하행이 바뀌는 곳이 회차점
        return list.mapIndexed { i, (stop, ud) ->
            val nextUd = list.getOrNull(i + 1)?.second
            stop.copy(turn = ud != null && nextUd != null && ud != nextUd)
        }
    }

    // ───────────────────────── 정류장 찾기 ─────────────────────────

    suspend fun searchStops(query: String): BusResult<BusStop> = gather(
        { seoulStops(query) }, { gyeonggiStops(query) }, { incheonStops(query) },
    ) { all -> dedupStops(all).sortedWith(compareBy<BusStop> { if (it.name == query) 0 else 1 }.thenBy { it.name.length }) }

    private fun seoulStops(q: String): List<BusStop> =
        call(BusRegion.SEOUL, "정류장", "$SEOUL/stationinfo/getStationByName?serviceKey=$keyParam&stSrch=${enc(q)}").mapNotNull { r ->
            val (lat, lng) = BusGeo.latLng(r.d("tmX", "gpsX"), r.d("tmY", "gpsY")) ?: BusGeo.latLng(r.d("posX"), r.d("posY")) ?: return@mapNotNull null
            BusStop(BusRegion.SEOUL, r.s("stId", "stationId") ?: return@mapNotNull null, r.s("arsId"),
                r.s("stNm", "stationNm") ?: return@mapNotNull null, lat, lng)
        }

    private fun gyeonggiStops(q: String): List<BusStop> =
        call(BusRegion.GYEONGGI, "정류장", "$GBIS/busstationservice/v2/getBusStationListv2?serviceKey=$keyParam&keyword=${enc(q)}&format=xml").mapNotNull { r ->
            gyeonggiStop(r)
        }

    private fun gyeonggiStop(r: Map<String, String>): BusStop? {
        val (lat, lng) = BusGeo.latLng(r.d("x"), r.d("y")) ?: return null
        return BusStop(BusRegion.GYEONGGI, r.s("stationId") ?: return null, r.s("mobileNo"),
            r.s("stationName") ?: return null, lat, lng,
            distanceM = r.s("distance")?.toDoubleOrNull()?.toInt(),
        ).let { if (r.s("regionName") == "서울") it.copy(cityCode = "서울") else it }
    }

    private fun incheonStops(q: String): List<BusStop> {
        val city = incheonCity()
        return call(BusRegion.INCHEON, "정류장",
            "$TAGO/BusSttnInfoInqireService/getSttnNoList?serviceKey=$keyParam&cityCode=$city&nodeNm=${enc(q)}&numOfRows=60&pageNo=1&_type=xml",
        ).mapNotNull { r -> tagoStop(r, city) }
    }

    private fun tagoStop(r: Map<String, String>, city: String): BusStop? {
        val lat = r.d("gpslati", "gpsLati") ?: return null
        val lng = r.d("gpslong", "gpsLong") ?: return null
        return BusStop(BusRegion.INCHEON, r.s("nodeid", "nodeId") ?: return null, r.s("nodeno", "nodeNo"),
            r.s("nodenm", "nodeNm") ?: return null, lat, lng, cityCode = r.s("citycode", "cityCode") ?: city)
    }

    // ───────────────────────── 내 주변 정류장 ─────────────────────────

    suspend fun nearbyStops(lat: Double, lng: Double): BusResult<BusStop> = gather(
        {
            call(BusRegion.SEOUL, "정류장", "$SEOUL/stationinfo/getStationByPos?serviceKey=$keyParam&tmX=$lng&tmY=$lat&radius=500").mapNotNull { r ->
                val (la, ln) = BusGeo.latLng(r.d("gpsX"), r.d("gpsY")) ?: BusGeo.latLng(r.d("posX"), r.d("posY")) ?: return@mapNotNull null
                BusStop(BusRegion.SEOUL, r.s("stationId", "stId") ?: return@mapNotNull null, r.s("arsId"),
                    r.s("stationNm", "stNm") ?: return@mapNotNull null, la, ln)
            }
        },
        {
            call(BusRegion.GYEONGGI, "정류장", "$GBIS/busstationservice/v2/getBusStationAroundListv2?serviceKey=$keyParam&x=$lng&y=$lat&format=xml")
                .mapNotNull { gyeonggiStop(it) }
        },
        {
            val city = incheonCity()
            call(BusRegion.INCHEON, "정류장",
                "$TAGO/BusSttnInfoInqireService/getCrdntPrxmtSttnList?serviceKey=$keyParam&gpsLati=$lat&gpsLong=$lng&numOfRows=60&pageNo=1&_type=xml",
            ).mapNotNull { tagoStop(it, city) }.filter { it.cityCode == city }
        },
    ) { all ->
        dedupStops(all)
            .map { it.copy(distanceM = BusGeo.meters(lat, lng, it.lat, it.lng).toInt()) }
            .filter { (it.distanceM ?: 0) <= 700 }
            .sortedBy { it.distanceM }
            .take(30)
    }

    /** 같은 정류장이 여러 지역 자료에 겹쳐 나오면 하나만 (그 지역 자료를 먼저) */
    private fun dedupStops(all: List<BusStop>): List<BusStop> {
        val out = ArrayList<BusStop>()
        val sorted = all.sortedBy {
            when {
                it.region == BusRegion.GYEONGGI && it.cityCode == "서울" -> 3
                else -> it.region.ordinal
            }
        }
        for (s in sorted) {
            val dup = out.any { o ->
                o.name.replace(" ", "") == s.name.replace(" ", "") && BusGeo.meters(o.lat, o.lng, s.lat, s.lng) < 30 ||
                    (o.region == s.region && o.id == s.id)
            }
            if (!dup) out += s
        }
        return out
    }

    // ───────────────────────── 도착 정보 ─────────────────────────

    suspend fun arrivals(stop: BusStop): BusResult<BusArrival> = withContext(Dispatchers.IO) {
        try {
            val list = when (stop.region) {
                BusRegion.SEOUL -> seoulArrivals(stop)
                BusRegion.GYEONGGI -> gyeonggiArrivals(stop)
                BusRegion.INCHEON -> incheonArrivals(stop)
            }
            BusResult(list.sortedWith(compareBy<BusArrival> { it.sortSec }.thenBy { it.routeName }))
        } catch (e: Fail) {
            BusResult(emptyList(), listOf(e.text))
        } catch (e: Exception) {
            BusResult(emptyList(), listOf("${stop.region.label} 도착: 정보를 받지 못했어요"))
        }
    }

    /** 이 정류장에 이 노선 버스가 언제 오는지 한 줄 (기다리는 동안 전광판에) */
    suspend fun arrivalFor(stop: BusStop, route: BusRoute): String? {
        val r = arrivals(stop)
        return r.items.firstOrNull { it.routeId == route.id || it.routeName == route.name }?.first
    }

    private fun seoulArrivals(stop: BusStop): List<BusArrival> {
        val ars = stop.number?.takeIf { it.isNotBlank() } ?: throw Fail("서울 도착: 이 정류장은 번호가 없어서 도착 정보를 못 받아요")
        return call(BusRegion.SEOUL, "도착", "$SEOUL/stationinfo/getStationByUid?serviceKey=$keyParam&arsId=${enc(ars)}").mapNotNull { r ->
            val name = r.s("rtNm", "busRouteAbrv") ?: return@mapNotNull null
            val (type, color) = BusColors.seoul(r.s("routeType"))
            val m1 = seoulMsg(r.s("arrmsg1"))
            val m2 = seoulMsg(r.s("arrmsg2"))
            BusArrival(r.s("busRouteId") ?: name, name, type, color, r.s("adirection")?.let { "$it 방면" },
                m1.first, m2.first.takeIf { r.s("arrmsg2") != null }, m1.second)
        }
    }

    private fun gyeonggiArrivals(stop: BusStop): List<BusArrival> {
        val via = runCatching {
            call(BusRegion.GYEONGGI, "정류장", "$GBIS/busstationservice/v2/getBusStationViaRouteListv2?serviceKey=$keyParam&stationId=${enc(stop.id)}&format=xml")
        }.getOrNull().orEmpty()
        val arr = call(BusRegion.GYEONGGI, "도착", "$GBIS/busarrivalservice/v2/getBusArrivalListv2?serviceKey=$keyParam&stationId=${enc(stop.id)}&format=xml")
        val byRoute = arr.associateBy { it.s("routeId") }
        val routeIds = (via.mapNotNull { it.s("routeId") } + arr.mapNotNull { it.s("routeId") }).distinct()
        return routeIds.mapNotNull { id ->
            val v = via.firstOrNull { it.s("routeId") == id }
            val a = byRoute[id]
            val name = v?.s("routeName") ?: a?.s("routeName") ?: return@mapNotNull null
            val (type, color) = BusColors.gyeonggi(v?.s("routeTypeCd") ?: a?.s("routeTypeCd"), v?.s("routeTypeName"))
            val p1 = a?.s("predictTime1")?.toIntOrNull()
            val p2 = a?.s("predictTime2")?.toIntOrNull()
            val first = when {
                a == null -> "도착 정보 없음"
                p1 == null -> if (a.s("flag") == "WAIT") "출발 대기" else "도착 정보 없음"
                else -> minutesText(p1, a.s("locationNo1")?.toIntOrNull())
            }
            val second = p2?.let { minutesText(it, a?.s("locationNo2")?.toIntOrNull()) }
            BusArrival(id, name, type, color, (v?.s("routeDestName") ?: a?.s("routeDestName"))?.let { "$it 방면" },
                first, second, p1?.times(60) ?: 99_999)
        }
    }

    private fun incheonArrivals(stop: BusStop): List<BusArrival> {
        val city = stop.cityCode?.takeIf { it.all(Char::isDigit) } ?: incheonCity()
        val rows = call(BusRegion.INCHEON, "도착",
            "$TAGO/ArvlInfoInqireService/getSttnAcctoArvlPrearngeInfoList?serviceKey=$keyParam&cityCode=$city&nodeId=${enc(stop.id)}&numOfRows=100&pageNo=1&_type=xml",
        )
        return rows.groupBy { it.s("routeid", "routeId") ?: it.s("routeno", "routeNo") ?: "" }.mapNotNull { (id, list) ->
            if (id.isEmpty()) return@mapNotNull null
            val sorted = list.sortedBy { it.s("arrtime", "arrTime")?.toIntOrNull() ?: 99_999 }
            val r0 = sorted.first()
            val (type, color) = BusColors.byName(r0.s("routetp", "routeTp"))
            fun text(r: Map<String, String>): String {
                val sec = r.s("arrtime", "arrTime")?.toIntOrNull() ?: return "도착 정보 없음"
                return secondsText(sec, r.s("arrprevstationcnt", "arrPrevStationCnt")?.toIntOrNull())
            }
            BusArrival(id, r0.s("routeno", "routeNo") ?: id, type, color, null,
                text(r0), sorted.getOrNull(1)?.let { text(it) }, r0.s("arrtime", "arrTime")?.toIntOrNull() ?: 99_999)
        }
    }

    private suspend fun <T> gather(
        vararg jobs: () -> List<T>,
        finish: (List<T>) -> List<T>,
    ): BusResult<T> = withContext(Dispatchers.IO) {
        coroutineScope {
            val results = jobs.map { job ->
                async {
                    try {
                        Result.success(job())
                    } catch (e: Fail) {
                        Result.failure(e)
                    } catch (e: Exception) {
                        Result.failure(Fail("정보를 받지 못했어요"))
                    }
                }
            }.awaitAll()
            val items = results.flatMap { it.getOrNull().orEmpty() }
            val errors = results.mapNotNull { (it.exceptionOrNull() as? Fail)?.text }
            BusResult(finish(items), errors)
        }
    }

    companion object {
        const val SEOUL = "http://ws.bus.go.kr/api/rest"
        const val GBIS = "https://apis.data.go.kr/6410000"
        const val TAGO = "https://apis.data.go.kr/1613000"

        @Volatile
        private var cachedIncheon: String? = null

        /**
         * 인증키 칸 정리: 주소 전체를 붙여 넣어도 serviceKey 값만,
         * 공공데이터포털의 '인코딩'·'디코딩' 키 둘 다 받음.
         */
        fun cleanKey(raw: String): String {
            val t = raw.trim()
            Regex("[?&][Ss]ervice[Kk]ey=([^&\\s]+)").find(t)?.let { return it.groupValues[1] }
            return t.filter { !it.isWhitespace() && it.code < 128 }
        }

        fun httpGet(url: String): HttpReply {
            val conn = URL(url).openConnection() as HttpURLConnection
            return try {
                conn.connectTimeout = 8_000
                conn.readTimeout = 10_000
                conn.setRequestProperty("Accept", "application/xml, text/xml, */*")
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                HttpReply(code, stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty())
            } finally {
                conn.disconnect()
            }
        }

        /** 서울 도착 문구 다듬기: "3분12초후[2번째 전]" → "3분 12초 후 · 2정거장 전" (정렬용 초도 같이) */
        fun seoulMsg(raw: String?): Pair<String, Int> {
            val t = raw?.trim().orEmpty()
            if (t.isEmpty()) return "도착 정보 없음" to 99_999
            if (t.contains("곧 도착")) return "곧 도착" to 30
            if (t.contains("운행종료") || t.contains("운행 종료")) return "운행 종료" to 99_998
            if (t.contains("출발대기") || t.contains("출발 대기")) return "출발 대기" to 50_000
            val m = Regex("(\\d+)분(?:(\\d+)초)?").find(t)
            val stops = Regex("\\[(\\d+)번째").find(t)?.groupValues?.get(1)?.toIntOrNull()
            if (m != null) {
                val min = m.groupValues[1].toInt()
                val sec = m.groupValues[2].toIntOrNull() ?: 0
                val label = (if (sec > 0) "${min}분 ${sec}초 후" else "${min}분 후") + (stops?.let { " · ${it}정거장 전" } ?: "")
                return label to (min * 60 + sec)
            }
            val sec = Regex("(\\d+)초").find(t)?.groupValues?.get(1)?.toIntOrNull()
            if (sec != null) return "곧 도착" to sec
            return t to 60_000
        }

        fun minutesText(min: Int, stops: Int?): String =
            (if (min <= 1) "곧 도착" else "${min}분 후") + (stops?.takeIf { it > 0 }?.let { " · ${it}정거장 전" } ?: "")

        fun secondsText(sec: Int, stops: Int?): String =
            (if (sec < 90) "곧 도착" else "${(sec + 30) / 60}분 후") + (stops?.takeIf { it > 0 }?.let { " · ${it}정거장 전" } ?: "")
    }
}
