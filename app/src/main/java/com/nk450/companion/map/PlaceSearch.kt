// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLEncoder

data class Place(val name: String, val detail: String, val at: LatLon)

/** OpenStreetMap place search through the public Photon server. Called only when Search is tapped. */
object PlaceSearch {
    fun find(query: String, near: LatLon?, open: (URL) -> URLConnection): List<Place> {
        val bias = near?.let { "&lat=${it.lat}&lon=${it.lon}" }.orEmpty()
        val c = open(URL("https://photon.komoot.io/api/?limit=8&lang=en&q=${URLEncoder.encode(query, "UTF-8")}$bias")) as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", TileStore.USER_AGENT)
            if (c.responseCode != 200) throw IOException("search server answered ${c.responseCode}")
            val list = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray("features")
            return (0 until list.length()).map { i ->
                val f = list.getJSONObject(i)
                val p = f.getJSONObject("properties")
                val xy = f.getJSONObject("geometry").getJSONArray("coordinates")
                val parts = listOf("name", "street", "district", "city", "county", "state").map { p.optString(it) }.filter { it.isNotEmpty() }.distinct()
                Place(parts.firstOrNull() ?: "Unnamed place", parts.drop(1).joinToString(", "), LatLon(xy.getDouble(1), xy.getDouble(0)))
            }
        } finally { c.disconnect() }
    }
}
