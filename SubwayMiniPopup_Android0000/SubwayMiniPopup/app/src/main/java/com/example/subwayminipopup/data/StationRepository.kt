package com.example.subwayminipopup.data

import android.content.Context
import org.json.JSONArray
import kotlin.math.*

class StationRepository(private val context: Context) {

    private val stations: List<Station> by lazy { loadStations() }

    private fun loadStations(): List<Station> {
        val jsonStr = context.assets.open("stations.json")
            .bufferedReader()
            .use { it.readText() }
        val array = JSONArray(jsonStr)
        val result = ArrayList<Station>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            result.add(
                Station(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    line = obj.getString("line"),
                    shortLine = obj.getString("shortLine"),
                    colorHex = obj.getString("color"),
                    seq = obj.getInt("seq"),
                    lat = obj.getDouble("lat"),
                    lng = obj.getDouble("lng")
                )
            )
        }
        return result
    }

    fun getAllStations(): List<Station> = stations

    fun getStationsByLine(line: String): List<Station> =
        stations.filter { it.line == line }.sortedBy { it.seq }

    fun findNearestStations(
        lat: Double,
        lng: Double,
        lineFilter: String? = null,
        limit: Int = 5
    ): List<Pair<Station, Double>> {
        val pool = if (lineFilter.isNullOrBlank()) stations else stations.filter { it.line == lineFilter || it.shortLine == lineFilter }
        return pool
            .map { it to haversineMeters(lat, lng, it.lat, it.lng) }
            .sortedBy { it.second }
            .take(limit)
    }

    companion object {
        private const val EARTH_RADIUS_M = 6371000.0

        fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return EARTH_RADIUS_M * c
        }

        fun bearingDegrees(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dLambda = Math.toRadians(lng2 - lng1)
            val y = sin(dLambda) * cos(phi2)
            val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }

        fun angleDiffDegrees(a: Double, b: Double): Double {
            val diff = abs(a - b) % 360.0
            return if (diff > 180.0) 360.0 - diff else diff
        }
    }
}
