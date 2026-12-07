package com.example.subwayminipopup.data

data class Station(
    val id: String,
    val name: String,
    val line: String,
    val shortLine: String,
    val colorHex: String,
    val seq: Int,
    val lat: Double,
    val lng: Double
)

enum class DestinationAlertLevel {
    NONE,
    ONE_STOP_BEFORE_TRANSFER,
    ARRIVED_TRANSFER,
    ONE_STOP_BEFORE,
    ARRIVED
}

data class SubwayRouteState(
    val line: String = "",
    val shortLine: String = "",
    val lineColorHex: String = "#0052A4",
    val prevStation: Station? = null,
    val currentStation: Station? = null,
    val nextStation: Station? = null,
    val directionLabel: String = "이동 방향 탐색 중",
    val distanceMeters: Int = 0,
    val progressPercent: Int = 0,
    val transferLines: List<String> = emptyList(),
    val alertLevel: DestinationAlertLevel = DestinationAlertLevel.NONE,
    val nextTransferStationName: String? = null,
    val nextTransferTargetLine: String? = null,
    val nextTransferBound: String? = null,
    val fastTransferDoor: String? = null,
    val remainingStopsToGoal: Int? = null,
    val isInTransit: Boolean = false,
    val isSignalWeak: Boolean = false,
    val isPreviewMode: Boolean = false,
    val statusMessage: String = "GPS 신호를 수신하고 있습니다..."
)
