package com.example.subwayminipopup.data

import android.content.Context
import android.content.SharedPreferences

/**
 * 설정 저장소. 원본 앱과 같은 파일/키("subway_prefs")를 써서
 * 업데이트 설치 후에도 기존 즐겨찾기·팝업 위치·목적지가 그대로 유지됩니다.
 */
class AppPrefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** "AUTO" 또는 노선 계열 키("2호선", "인천1" …). 예전 값("인천1호선")도 자동 변환 */
    var selectedLine: String
        get() = normalizeLine(sp.getString("selected_line", AUTO) ?: AUTO)
        set(v) = sp.edit().putString("selected_line", v).apply()

    var destination: String?
        get() = sp.getString("destination_station", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("destination_station", v).apply()

    var favorites: List<String>
        get() = splitList(sp.getString("favorite_stations", DEFAULT_FAVORITES))
        set(v) = sp.edit().putString("favorite_stations", v.distinct().joinToString(",")).apply()

    var recents: List<String>
        get() = splitList(sp.getString("recent_destinations", ""))
        set(v) = sp.edit().putString("recent_destinations", v.distinct().take(MAX_RECENTS).joinToString(",")).apply()

    fun pushRecent(name: String) {
        recents = listOf(name) + recents.filter { it != name }
    }

    fun toggleFavorite(name: String): Boolean {
        val cur = favorites
        val added = name !in cur
        favorites = if (added) cur + name else cur - name
        return added
    }

    var routeMode: RouteMode
        get() = RouteMode.from(sp.getString("route_mode", null))
        set(v) = sp.edit().putString("route_mode", v.name).apply()

    /**
     * 목적지별로 '이 길로 고정'한 환승역 차례. null = 고정 안 함(고르는 방식대로),
     * 빈 목록 = 갈아타지 않는 길로 고정.
     */
    fun routeVia(destination: String?): List<String>? {
        if (destination.isNullOrBlank()) return null
        val o = runCatching { org.json.JSONObject(sp.getString("route_via", "{}") ?: "{}") }.getOrNull() ?: return null
        if (!o.has(destination)) return null
        val v = o.optString(destination)
        return if (v.isBlank()) emptyList() else v.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun setRouteVia(destination: String, via: List<String>?) {
        val o = runCatching { org.json.JSONObject(sp.getString("route_via", "{}") ?: "{}") }.getOrNull() ?: org.json.JSONObject()
        if (via == null) o.remove(destination) else o.put(destination, via.joinToString(","))
        sp.edit().putString("route_via", o.toString()).apply()
    }

    /** 서울 열린데이터광장 '실시간 지하철' 인증키 (실시간 도착 정보용) */
    var arrivalApiKey: String
        get() = cleanApiKey(sp.getString("arrival_api_key", "").orEmpty())
        set(v) = sp.edit().putString("arrival_api_key", cleanApiKey(v)).apply()

    var alertVibrate: Boolean
        get() = sp.getBoolean("alert_vibrate", true)
        set(v) = sp.edit().putBoolean("alert_vibrate", v).apply()

    var alertTts: Boolean
        get() = sp.getBoolean("alert_tts", false)
        set(v) = sp.edit().putBoolean("alert_tts", v).apply()

    /** 잠금화면/상단 팝업 알림 */
    var alertHeadsUp: Boolean
        get() = sp.getBoolean("alert_heads_up", true)
        set(v) = sp.edit().putBoolean("alert_heads_up", v).apply()

    /** 강력 알람: 확인 누를 때까지 알람음 반복 (잠든 경우 대비) */
    var alertStrong: Boolean
        get() = sp.getBoolean("alert_strong", false)
        set(v) = sp.edit().putBoolean("alert_strong", v).apply()

    /** 역마다 "이번 역은 ○○입니다" 음성 안내 */
    var announceEachStation: Boolean
        get() = sp.getBoolean("alert_each_station", false)
        set(v) = sp.edit().putBoolean("alert_each_station", v).apply()

    var alertStopsBefore: Int
        get() = sp.getInt("alert_stops_before", 1).coerceIn(1, 3)
        set(v) = sp.edit().putInt("alert_stops_before", v.coerceIn(1, 3)).apply()

    var popupAlpha: Int
        get() = sp.getInt("popup_alpha", 94).coerceIn(50, 100)
        set(v) = sp.edit().putInt("popup_alpha", v).apply()

    var popupScale: Float
        get() = sp.getFloat("popup_scale", 1.1f).coerceIn(MIN_POPUP_SCALE, MAX_POPUP_SCALE)
        set(v) = sp.edit().putFloat("popup_scale", v).apply()

    var popupX: Int
        get() = sp.getInt("popup_x", 40)
        set(v) = sp.edit().putInt("popup_x", v).apply()

    var popupY: Int
        get() = sp.getInt("popup_y", 180)
        set(v) = sp.edit().putInt("popup_y", v).apply()

    var popupCollapsed: Boolean
        get() = sp.getBoolean("popup_collapsed", false)
        set(v) = sp.edit().putBoolean("popup_collapsed", v).apply()

    /** 앱 화면 글자 크기 배율 */
    var appFontScale: Float
        get() = sp.getFloat("app_font_scale", 1.1f).coerceIn(1.0f, 1.6f)
        set(v) = sp.edit().putFloat("app_font_scale", v).apply()

    /** 출퇴근: 집·회사 역 이름 */
    var homeStation: String?
        get() = sp.getString("home_station", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("home_station", v).apply()

    var workStation: String?
        get() = sp.getString("work_station", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("work_station", v).apply()

    /** 지하에서 휴대폰 움직임으로 정거장 세기 */
    var motionCounting: Boolean
        get() = sp.getBoolean("motion_counting", true)
        set(v) = sp.edit().putBoolean("motion_counting", v).apply()

    /** 배터리 아끼기: 목적지가 멀면 위치를 덜 자주 확인 */
    var batterySaver: Boolean
        get() = sp.getBoolean("battery_saver", true)
        set(v) = sp.edit().putBoolean("battery_saver", v).apply()

    /** 막차가 가까우면 알림 */
    var lastTrainAlert: Boolean
        get() = sp.getBoolean("last_train_alert", true)
        set(v) = sp.edit().putBoolean("last_train_alert", v).apply()

    /** 화면: 0 어둡게, 1 밝게, 2 휴대폰 설정 따라 */
    var themeMode: Int
        get() = sp.getInt("theme_mode", THEME_DARK).coerceIn(0, 2)
        set(v) = sp.edit().putInt("theme_mode", v.coerceIn(0, 2)).apply()

    /** 전광판을 켜 둔 상태인지 (직접 끄면 false). 휴대폰이 앱을 멈췄다가 다시 살릴 때 씀 */
    var serviceWanted: Boolean
        get() = sp.getBoolean("service_wanted", false)
        set(v) = sp.edit().putBoolean("service_wanted", v).apply()

    // ───────── 내가 정한 길 (버스·지하철 이어서) ─────────

    /** 저장한 길 목록 (JSON) */
    var myTrips: String
        get() = sp.getString("my_trips", "[]") ?: "[]"
        set(v) = sp.edit().putString("my_trips", v).apply()

    /** 지금 안내 중인 길 (JSON). 없으면 null */
    var activeTrip: String?
        get() = sp.getString("active_trip", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("active_trip", v).apply()

    /** 지금 몇 번째 구간인지 */
    var activeTripLeg: Int
        get() = sp.getInt("active_trip_leg", 0)
        set(v) = sp.edit().putInt("active_trip_leg", v).apply()

    /** 출근·퇴근으로 정한 길의 아이디 (버스·지하철 이어서) */
    var tripCommuteWork: String?
        get() = sp.getString("trip_commute_work", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("trip_commute_work", v).apply()

    var tripCommuteHome: String?
        get() = sp.getString("trip_commute_home", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("trip_commute_home", v).apply()

    // ───────── 버스 ─────────

    /** 공공데이터포털 인증키 (버스: 서울·경기·인천 같이 씀) */
    var busApiKey: String
        get() = sp.getString("bus_api_key", "").orEmpty()
        set(v) = sp.edit().putString("bus_api_key", v.trim()).apply()

    /** 지금 타고 가는 버스 (JSON). 없으면 지하철 안내 */
    var busRide: String?
        get() = sp.getString("bus_ride", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("bus_ride", v).apply()

    /** 버스 즐겨찾기 (JSON 목록) */
    var busFavorites: String
        get() = sp.getString("bus_favorites", "[]") ?: "[]"
        set(v) = sp.edit().putString("bus_favorites", v).apply()

    /** 버스로 출근·퇴근 (저장해 두면 출근·퇴근 단추가 버스 안내로 켜짐) */
    var busCommuteWork: String?
        get() = sp.getString("bus_commute_work", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("bus_commute_work", v).apply()

    var busCommuteHome: String?
        get() = sp.getString("bus_commute_home", null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString("bus_commute_home", v).apply()

    var autoLaunch: Boolean
        get() = sp.getBoolean("auto_launch_enabled", true)
        set(v) = sp.edit().putBoolean("auto_launch_enabled", v).apply()

    private fun splitList(raw: String?): List<String> =
        raw.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun normalizeLine(v: String): String = when {
        v.isBlank() -> AUTO
        v == "인천1호선" -> "인천1"
        v == "인천2호선" -> "인천2"
        v == "1호선(경부)" -> "1호선"
        else -> v
    }

    companion object {
        /**
         * 인증키 칸에 주소 전체를 붙여 넣어도 인증키만 골라냄.
         * 예: "http://swopenapi.seoul.go.kr/api/subway/abc123/json/..." → "abc123"
         */
        fun cleanApiKey(raw: String): String {
            val t = raw.trim()
            Regex("/subway/([A-Za-z0-9]+)").find(t)?.let { return it.groupValues[1] }
            Regex("seoul\\.go\\.kr(?::\\d+)?/([A-Za-z0-9]{16,})").find(t)?.let { return it.groupValues[1] }
            return t.filter { it.isLetterOrDigit() && it.code < 128 }
        }

        const val FILE = "subway_prefs"
        const val AUTO = "AUTO"
        const val MAX_RECENTS = 6
        const val THEME_DARK = 0
        const val THEME_LIGHT = 1
        const val THEME_SYSTEM = 2
        const val MIN_POPUP_SCALE = 0.8f
        const val MAX_POPUP_SCALE = 2.0f
        private const val DEFAULT_FAVORITES = "선유도,안양,강남,여의도"
    }
}
