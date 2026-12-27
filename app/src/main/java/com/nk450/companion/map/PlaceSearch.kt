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
        return ask("api/?limit=8&lang=en&q=${URLEncoder.encode(query, "UTF-8")}$bias", open)
    }

    /** Gas stations around a position, nearest first. Used when there is no offline map. */
    fun fuel(at: LatLon, open: (URL) -> URLConnection): List<Place> =
        ask("reverse?limit=15&lang=en&radius=15&osm_tag=amenity:fuel&lat=${at.lat}&lon=${at.lon}", open).sortedBy { MapMath.distance(it.at, at) }

    /** Short name of a position for the trip list, such as "Capitol Drive, Balanga". */
    fun nameOf(at: LatLon, open: (URL) -> URLConnection): String {
        val p = ask("reverse?limit=1&lang=en&lat=${at.lat}&lon=${at.lon}", open).firstOrNull() ?: return "Unnamed road"
        return (listOf(p.name) + p.detail.split(", ").filter { it.isNotEmpty() }.takeLast(3).take(1)).distinct().joinToString(", ")
    }

    private fun ask(path: String, open: (URL) -> URLConnection): List<Place> {
        val c = open(URL("https://photon.komoot.io/$path")) as HttpURLConnection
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
