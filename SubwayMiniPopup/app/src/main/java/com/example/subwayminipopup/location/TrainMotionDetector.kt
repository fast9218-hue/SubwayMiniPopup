package com.example.subwayminipopup.location

import kotlin.math.max
import kotlin.math.sqrt

/**
 * 휴대폰 흔들림(중력을 뺀 가속도)으로 열차가 '섰다' / '출발했다'를 알아냅니다.
 * GPS가 안 잡히는 지하에서 정거장을 세는 데 씁니다. 안드로이드와 분리한 순수 로직이라 시험하기 쉬워요.
 *
 * 1초씩 끊어서 흔들림 세기(RMS)를 재고
 * - 조용함이 [STOP_AFTER_STILL_MS] 넘게 이어지면 '섰다' (그 전에 [MIN_MOVING_MS] 넘게 달렸을 때만 정차로 셈)
 * - 흔들림이 [DEPART_AFTER_MOVE_MS] 넘게 이어지면 '출발했다'
 * - 걷거나 손으로 흔드는 큰 흔들림은 판정에서 뺌
 * 기기마다 센서 잡음이 달라서, 가장 조용했던 값을 바닥으로 보고 기준을 함께 올립니다.
 */
class TrainMotionDetector(private val onEvent: (Event) -> Unit = {}) {

    enum class Kind { STOP, DEPART }

    /** [atMs]: 실제로 서기(출발하기) 시작한 시각 */
    data class Event(val kind: Kind, val atMs: Long)

    /** 지금 달리는 중으로 보는지 */
    var isMoving = false
        private set

    /** 마지막 센서 값을 받은 시각 (센서가 살아 있는지 확인용) */
    var lastSampleMs = 0L
        private set

    /** 마지막으로 상태가 바뀐 시각 */
    var stateSinceMs = 0L
        private set

    private var winStartMs = -1L
    private var sumSq = 0.0
    private var count = 0

    private var movingMs = 0L
    private var stillRunMs = 0L
    private var stillRunStart = 0L
    private var moveRunMs = 0L
    private var moveRunStart = 0L

    /** 최근 창들의 RMS (바닥 잡음 추정용) */
    private val recent = ArrayDeque<Double>()

    fun reset() {
        isMoving = false
        winStartMs = -1L
        sumSq = 0.0
        count = 0
        movingMs = 0
        stillRunMs = 0
        moveRunMs = 0
        recent.clear()
    }

    /** 중력을 뺀 가속도 한 점 (m/s²) */
    fun onSample(x: Float, y: Float, z: Float, timeMs: Long) {
        if (lastSampleMs > 0 && timeMs - lastSampleMs > MAX_GAP_MS) {
            // 센서 값이 끊겼던 구간은 버림 (화면 꺼짐 등)
            winStartMs = -1L
            sumSq = 0.0
            count = 0
        }
        lastSampleMs = timeMs
        if (winStartMs < 0) winStartMs = timeMs
        sumSq += (x * x + y * y + z * z).toDouble()
        count++
        val len = timeMs - winStartMs
        if (len >= WINDOW_MS && count >= MIN_SAMPLES) {
            classify(sqrt(sumSq / count), winStartMs, len)
            winStartMs = timeMs
            sumSq = 0.0
            count = 0
        }
    }

    /** 시험용: 1초 창 하나를 바로 넣기 */
    fun onWindow(rms: Double, startMs: Long, lenMs: Long = WINDOW_MS) {
        lastSampleMs = startMs + lenMs
        classify(rms, startMs, lenMs)
    }

    private fun noiseFloor(): Double = (recent.minOrNull() ?: 0.0).coerceAtMost(FLOOR_CAP)

    private fun classify(rms: Double, startMs: Long, lenMs: Long) {
        recent.addLast(rms)
        while (recent.size > FLOOR_WINDOWS) recent.removeFirst()
        val floor = noiseFloor()
        val stillThr = max(STILL_RMS, floor * 1.8)
        val moveThr = max(MOVE_RMS, floor * 3.0)
        when {
            rms >= WALK_RMS -> {
                // 걷기·손 흔들림: 판정 보류, 이어지던 구간도 끊음
                stillRunMs = 0
                moveRunMs = 0
            }
            rms <= stillThr -> {
                if (stillRunMs == 0L) stillRunStart = startMs
                stillRunMs += lenMs
                moveRunMs = 0
                if (stillRunMs >= STOP_AFTER_STILL_MS && (isMoving || stateSinceMs == 0L)) {
                    val wasMoving = isMoving
                    isMoving = false
                    stateSinceMs = stillRunStart
                    if (wasMoving && movingMs >= MIN_MOVING_MS) onEvent(Event(Kind.STOP, stillRunStart))
                    movingMs = 0
                }
            }
            rms >= moveThr -> {
                if (moveRunMs == 0L) moveRunStart = startMs
                moveRunMs += lenMs
                stillRunMs = 0
                if (isMoving) {
                    movingMs += lenMs
                } else if (moveRunMs >= DEPART_AFTER_MOVE_MS) {
                    isMoving = true
                    stateSinceMs = moveRunStart
                    movingMs = moveRunMs
                    onEvent(Event(Kind.DEPART, moveRunStart))
                }
            }
            else -> {
                // 애매한 세기: 달리는 중이면 달린 것으로 (고르게 달릴 땐 조용함), 이어지던 구간은 유지
                if (isMoving) movingMs += lenMs
            }
        }
    }

    companion object {
        const val WINDOW_MS = 1_000L
        private const val MIN_SAMPLES = 5
        /** 이보다 오래 값이 안 오면 끊긴 것으로 봄 */
        const val MAX_GAP_MS = 3_000L
        /** 조용함 기준 (m/s²) */
        const val STILL_RMS = 0.06
        /** 흔들림 기준 (m/s²) */
        const val MOVE_RMS = 0.11
        /** 걷기·손 흔들림 */
        const val WALK_RMS = 1.2
        const val STOP_AFTER_STILL_MS = 9_000L
        const val DEPART_AFTER_MOVE_MS = 5_000L
        const val MIN_MOVING_MS = 30_000L
        private const val FLOOR_WINDOWS = 180
        /** 바닥 잡음은 이 이상으로 보지 않음 (달리는 중 값이 바닥으로 잡혀 '섰다'로 오판하지 않게) */
        private const val FLOOR_CAP = 0.045
    }
}
