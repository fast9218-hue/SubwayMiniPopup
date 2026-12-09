package com.example.subwayminipopup.data

import java.util.Calendar

/**
 * 출퇴근 목적지 고르기.
 * - 위치를 알면: 집역 근처(1.5km 안)면 회사로, 회사역 근처면 집으로
 * - 모르면 시간으로: 새벽 5시 ~ 오후 2시 전은 출근, 그 밖은 퇴근
 */
object Commute {
    enum class Target(val label: String, val icon: String) { WORK("출근", "🏢"), HOME("퇴근", "🏠") }

    const val NEAR_M = 1_500.0

    fun byTime(nowMs: Long): Target {
        val h = Calendar.getInstance(ServiceDay.ZONE).apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
        return if (h in 5..13) Target.WORK else Target.HOME
    }

    /** 집·회사 역 중 어디 가까이 있는지로 고름. 둘 다 멀면 null */
    fun byLocation(repo: StationRepository, home: String?, work: String?, lat: Double, lng: Double): Target? {
        if (home == null || work == null) return null
        val dh = distanceTo(repo, home, lat, lng) ?: return null
        val dw = distanceTo(repo, work, lat, lng) ?: return null
        return when {
            dh <= NEAR_M && dh < dw -> Target.WORK
            dw <= NEAR_M && dw < dh -> Target.HOME
            else -> null
        }
    }

    fun pick(repo: StationRepository, home: String?, work: String?, lat: Double?, lng: Double?, nowMs: Long): Target =
        (if (lat != null && lng != null) byLocation(repo, home, work, lat, lng) else null) ?: byTime(nowMs)

    fun destinationFor(target: Target, home: String?, work: String?): String? =
        if (target == Target.WORK) work else home

    private fun distanceTo(repo: StationRepository, name: String, lat: Double, lng: Double): Double? =
        repo.group(name)?.stations?.minOfOrNull { StationRepository.haversineMeters(lat, lng, it.lat, it.lng) }
}
