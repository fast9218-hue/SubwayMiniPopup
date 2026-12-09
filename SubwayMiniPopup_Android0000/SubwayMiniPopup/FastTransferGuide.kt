package com.example.subwayminipopup.location

import com.example.subwayminipopup.data.StationRepository

/**
 * 빠른 환승 칸 안내표 (원본 앱 데이터 그대로 유지).
 * direction: 타고 오는 노선에서의 진행 방향 (+1: 데이터 순번 증가 쪽, -1: 감소 쪽)
 */
object FastTransferGuide {

    private data class Key(val station: String, val fromLine: String, val direction: Int, val toLine: String)

    private val table: Map<Key, String> = mapOf(
        Key("노량진", "1호선", 1, "9호선") to "8-4 (급행 5-2)",
        Key("노량진", "1호선", -1, "9호선") to "3-1 (급행 6-3)",
        Key("노량진", "9호선", -1, "1호선") to "5-1",
        Key("노량진", "9호선", 1, "1호선") to "2-4",
        Key("신도림", "1호선", 1, "2호선") to "5-1 (급행 8-3)",
        Key("신도림", "1호선", -1, "2호선") to "2-3, 6-2",
        Key("구로", "1호선", 1, "1호선") to "3-4, 6-1, 10-4",
        Key("구로", "1호선", -1, "1호선") to "1-1, 5-4, 8-1",
        Key("부평", "1호선", 1, "인천1") to "9-2",
        Key("부평", "1호선", -1, "인천1") to "2-3",
        Key("주안", "1호선", 1, "인천2") to "9-4",
        Key("주안", "1호선", -1, "인천2") to "1-4",
        Key("온수", "1호선", 1, "7호선") to "10-4",
        Key("온수", "1호선", -1, "7호선") to "1-1",
        Key("가산디지털단지", "1호선", 1, "7호선") to "10-3",
        Key("가산디지털단지", "1호선", -1, "7호선") to "1-2",
        Key("금정", "1호선", 1, "4호선") to "모든 문 / 2-3",
        Key("금정", "1호선", -1, "4호선") to "모든 문 / 9-2",
        Key("시청", "1호선", 1, "2호선") to "10-4",
        Key("시청", "1호선", -1, "2호선") to "1-1",
        Key("서울역", "1호선", 1, "4호선") to "10-4",
        Key("서울역", "1호선", -1, "4호선") to "1-2",
        Key("종로3가", "1호선", 1, "3호선") to "6-1",
        Key("종로3가", "1호선", -1, "3호선") to "6-2",
        Key("종로3가", "1호선", 1, "5호선") to "6-1",
        Key("종로3가", "1호선", -1, "5호선") to "4-2, 7-3",
        Key("동대문", "1호선", 1, "4호선") to "9-3",
        Key("동대문", "1호선", -1, "4호선") to "1-3",
        Key("신길", "1호선", 1, "5호선") to "9-1",
        Key("신길", "1호선", -1, "5호선") to "2-3",
        Key("당산", "9호선", -1, "2호선") to "1-1",
        Key("당산", "9호선", 1, "2호선") to "4-4",
        Key("여의도", "9호선", -1, "5호선") to "2-4",
        Key("여의도", "9호선", 1, "5호선") to "4-3",
        Key("여의도", "5호선", -1, "9호선") to "5-4",
        Key("여의도", "5호선", 1, "9호선") to "4-1",
        Key("동작", "9호선", -1, "4호선") to "6-4",
        Key("동작", "9호선", 1, "4호선") to "1-1",
        Key("고속터미널", "9호선", -1, "3호선") to "4-1",
        Key("고속터미널", "9호선", 1, "3호선") to "1-4",
        Key("고속터미널", "9호선", -1, "7호선") to "4-1",
        Key("고속터미널", "9호선", 1, "7호선") to "1-4",
        Key("종합운동장", "9호선", -1, "2호선") to "4-1",
        Key("종합운동장", "9호선", 1, "2호선") to "6-1",
        Key("석촌", "9호선", -1, "8호선") to "3-3 / 6-4",
        Key("석촌", "9호선", 1, "8호선") to "4-2 / 1-1",
        Key("올림픽공원", "9호선", -1, "5호선") to "1-2 / 4-2",
        Key("올림픽공원", "9호선", 1, "5호선") to "6-3 / 3-3",
    )

    fun fastDoor(stationName: String, fromShortLine: String, direction: Int, toShortLine: String): String? {
        if (direction == 0) return null
        return table[Key(StationRepository.cleanName(stationName), fromShortLine, direction, toShortLine)]
    }
}
