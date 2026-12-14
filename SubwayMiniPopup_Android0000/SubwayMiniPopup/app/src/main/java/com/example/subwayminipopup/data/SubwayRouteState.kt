package com.example.subwayminipopup.data

/** 목적지/환승 알림 단계 (우선순위 높은 순으로 판정) */
enum class DestinationAlertLevel {
    NONE,
    /** 환승역 N정거장 전 */
    APPROACHING_TRANSFER,
    /** 지금 역에서 환승 */
    AT_TRANSFER,
    /** 목적지 N정거장 전 */
    APPROACHING,
    /** 목적지 도착 */
    ARRIVED,
    /** 목적지를 지나침 */
    PASSED,
    /** 목적지 반대 방향으로 가는 중 */
    WRONG_DIRECTION;

    val isUrgent: Boolean get() = this == ARRIVED || this == PASSED || this == WRONG_DIRECTION
}

/** 경로 고르는 방식 */
enum class RouteMode(val label: String, val icon: String) {
    FAST("빠른 길", "⚡"),
    FEW_TRANSFERS("환승 적은 길", "🔁"),
    FEW_STOPS("역 적은 길", "📍");

    companion object {
        fun from(name: String?): RouteMode = entries.firstOrNull { it.name == name } ?: FAST
    }
}

/** 경로 후보 하나. 여러 방식이 같은 길을 고르면 [modes]에 함께 들어감 */
data class RouteOption(
    val plan: RoutePlan,
    val modes: List<RouteMode>,
    /** 갈아타는 역 이름 차례 (없으면 갈아타지 않는 길). 이 길로 '고정'할 때 씀 */
    val via: List<String> = emptyList(),
) {
    val mode: RouteMode get() = modes.firstOrNull() ?: RouteMode.FAST
}

/** 위치 한 번 (안드로이드 Location과 분리해서 로직을 순수하게 유지) */
data class Fix(
    val lat: Double,
    val lng: Double,
    val timeMs: Long,
    val speedMps: Float? = null,
    val bearingDeg: Float? = null,
    val accuracyM: Float? = null,
)

/** 한 노선으로 쭉 타는 구간 */
data class RouteSegment(
    val line: String,
    val shortLine: String,
    val colorHex: String,
    val stations: List<Station>,
    /** "소요산 방면", "외선순환" 등 */
    val boundLabel: String,
    val seconds: Int,
) {
    val from: Station get() = stations.first()
    val to: Station get() = stations.last()
    val stops: Int get() = stations.size - 1
}

/** 출발역 → 목적지 경로 */
data class RoutePlan(
    val origin: Station,
    val segments: List<RouteSegment>,
    val totalSeconds: Int,
    /** 지금 서 있는 역에서 바로 다른 호선으로 갈아타야 하는 경우 */
    val startsWithTransfer: Boolean = false,
) {
    val transfers: Int get() = (segments.size - 1).coerceAtLeast(0) + if (startsWithTransfer) 1 else 0
    val totalStops: Int get() = segments.sumOf { it.stops }
    val destination: Station? get() = segments.lastOrNull()?.to
    val isArrived: Boolean get() = segments.isEmpty()
    val totalMinutes: Int get() = ((totalSeconds + 59) / 60).coerceAtLeast(1)
}

/** 화면/알림에 그릴 현재 상태 */
data class SubwayRouteState(
    val line: String = "",
    val shortLine: String = "",
    val lineColorHex: String = "#64748B",
    val prevStation: Station? = null,
    val currentStation: Station? = null,
    val nextStation: Station? = null,
    val directionLabel: String = "",
    /** 현재역까지 거리(m) */
    val distanceMeters: Int = 0,
    /** 현재역 → 다음역 진행률 0~100 */
    val progressPercent: Int = 0,
    val transferLines: List<String> = emptyList(),
    val alertLevel: DestinationAlertLevel = DestinationAlertLevel.NONE,
    val destinationName: String? = null,
    val remainingStops: Int? = null,
    val remainingMinutes: Int? = null,
    /** 도착 예정 시각 "14:32" */
    val etaText: String? = null,
    val nextTransferStation: String? = null,
    val nextTransferLine: String? = null,
    val nextTransferBound: String? = null,
    val fastTransferDoor: String? = null,
    val stopsToTransfer: Int? = null,
    val route: RoutePlan? = null,
    /** 방향을 실제 이동이 아니라 목적지 기준으로 추정한 경우 */
    val directionGuessed: Boolean = false,
    val isSignalWeak: Boolean = false,
    /** 신호가 끊겨 시간 기준으로 위치를 추정한 경우 */
    val isEstimated: Boolean = false,
    val isPreviewMode: Boolean = false,
    val isLocked: Boolean = false,
    val isOutOfRange: Boolean = false,
    /** GPS 없이 휴대폰 움직임(정차 횟수)으로 센 위치 */
    val isMotionCounted: Boolean = false,
    /** 지하에서 센 위치로 목적지 역에 선 것 같음 (역 이름 확인 필요) */
    val likelyAtDestination: Boolean = false,
    /** 목적지 빠른 하차 문 안내 "계단 2-3 · 4-2   엘리베이터 3-4" */
    val quickExit: String? = null,
    val quickExitShort: String? = null,
    val quickExitSpoken: String? = null,
    /** 막차 안내 한 줄 (가까울 때만) */
    val lastTrainNote: String? = null,
    /** 막차를 놓칠 수 있음 / 15분 안 */
    val lastTrainUrgent: Boolean = false,
    val statusMessage: String = "",
    /** 버스 타고 가는 중 (정류장·노선 번호로 표시) */
    val isBus: Boolean = false,
    /** 버스를 아직 기다리는 중 */
    val busWaiting: Boolean = false,
) {
    /** 남은 정거장 단위: 지하철 '역', 버스 '정거장' */
    val stopUnit: String get() = if (isBus) "정거장" else "역"

    /** 역 이름 뒤에 붙이는 말: 지하철은 '역', 버스 정류장은 그대로 */
    fun placeName(name: String): String = if (isBus) name else "${name}역"
}
