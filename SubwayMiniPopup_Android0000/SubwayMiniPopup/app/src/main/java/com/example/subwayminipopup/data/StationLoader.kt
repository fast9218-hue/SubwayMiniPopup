package com.example.subwayminipopup.data

import android.content.Context
import org.json.JSONArray

/** assets/stations.json → [StationRepository] (앱 전체에서 하나만 만들어 공유) */
object StationLoader {
    @Volatile
    private var cached: StationRepository? = null

    fun get(context: Context): StationRepository =
        cached ?: synchronized(this) {
            cached ?: load(context.applicationContext).also { cached = it }
        }

    private fun load(context: Context): StationRepository {
        val text = context.assets.open("stations.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val arr = JSONArray(text)
        val list = ArrayList<Station>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                Station(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    line = o.getString("line"),
                    shortLine = o.optString("shortLine", o.getString("line")),
                    colorHex = o.optString("color", "#64748B"),
                    seq = o.getInt("seq"),
                    lat = o.getDouble("lat"),
                    lng = o.getDouble("lng"),
                    mps = o.optDouble("mps", Station.DEFAULT_MPS),
                )
            )
        }
        return StationRepository(list)
    }
}
