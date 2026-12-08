package com.example.subwayminipopup.data

/**
 * 역 하나 (노선 항목별로 별도). 같은 이름의 역이 여러 노선에 있으면 환승역입니다.
 * stations.json 형식과 1:1로 대응합니다.
 */
data class Station(
    val id: String,
    val name: String,
    /** 노선 항목 이름. 예: "1호선", "1호선(경부)", "5호선(마천)", "인천1호선" */
    val line: String,
    /** 노선 계열(잠금 키). 예: "1호선", "인천1", "수인분당선" */
    val shortLine: String,
    val colorHex: String,
    val seq: Int,
    val lat: Double,
    val lng: Double,
    /** 이 노선의 평균 주행 속도(m/s, 정차 시간 제외). 시간표 자료로 노선마다 맞춤 */
    val mps: Double = DEFAULT_MPS,
) {
    /** 같은 역을 묶는 이름. 예: "불암산(당고개)" → "불암산", "양평(경의중앙선)"은 그대로 */
    val cleanName: String = StationRepository.cleanName(name)

    companion object {
        const val DEFAULT_MPS = 10.5
    }
}

/** 같은 이름으로 묶인 역(환승역이면 여러 호선). 검색 결과 단위. */
data class StationGroup(val name: String, val stations: List<Station>) {
    /** 이 역을 지나는 노선 계열 목록 (중복 제거, 정렬) */
    val families: List<String> get() = stations.map { it.shortLine }.distinct()
}

/** 호선 선택 칩에 쓰는 노선 계열 정보 */
data class LineFamily(val key: String, val label: String, val colorHex: String)
