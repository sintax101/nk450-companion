// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.nav

import com.nk450.companion.map.LatLon
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.TileStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

/** One step of a route. [begin] is the index of the route point where the turn happens. */
data class Maneuver(val type: Int, val street: String, val begin: Int, val seconds: Double, val exit: Int)

class Route(val points: List<LatLon>, val maneuvers: List<Maneuver>) {
    /** Metres from the start to each point. */
    val along = DoubleArray(points.size).also { for (i in 1 until points.size) it[i] = it[i - 1] + MapMath.distance(points[i - 1], points[i]) }
    val meters get() = along.last()
    val seconds get() = maneuvers.sumOf { it.seconds }
}

class NoRouteException(message: String) : IOException(message)

/** Motorcycle routes from the public Valhalla server, based on OpenStreetMap. */
object Router {
    private const val ADDRESS = "https://valhalla1.openstreetmap.de/route"

    fun request(from: LatLon, heading: Int?, to: LatLon, avoidExpressways: Boolean): String {
        fun place(p: LatLon) = JSONObject().put("lat", p.lat).put("lon", p.lon)
        val start = place(from)
        if (heading != null) start.put("heading", heading).put("heading_tolerance", 60)
        val costing = JSONObject().put("use_trails", 0).put("use_ferry", 0)
            .put("use_highways", if (avoidExpressways) 0 else 1)
        if (avoidExpressways) costing.put("use_tolls", 0)
        return JSONObject().put("locations", JSONArray().put(start).put(place(to)))
            .put("costing", "motorcycle").put("costing_options", JSONObject().put("motorcycle", costing))
            .put("units", "kilometers").put("language", "en-US").toString()
    }

    fun find(from: LatLon, heading: Int?, to: LatLon, avoidExpressways: Boolean, open: (URL) -> URLConnection): Route {
        val c = open(URL(ADDRESS)) as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("User-Agent", TileStore.USER_AGENT)
            c.outputStream.use { it.write(request(from, heading, to, avoidExpressways).toByteArray()) }
            if (c.responseCode == 400) throw NoRouteException("no road route to that place")
            if (c.responseCode != 200) throw IOException("route server answered ${c.responseCode}")
            return parse(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    }

    fun parse(json: String): Route {
        val leg = JSONObject(json).getJSONObject("trip").getJSONArray("legs").getJSONObject(0)
        val points = decode(leg.getString("shape"))
        if (points.size < 2) throw NoRouteException("you are already there")
        val list = leg.getJSONArray("maneuvers")
        return Route(points, (0 until list.length()).map { i ->
            val m = list.getJSONObject(i)
            val names = m.optJSONArray("begin_street_names") ?: m.optJSONArray("street_names")
            Maneuver(m.getInt("type"), names?.optString(0).orEmpty(), m.getInt("begin_shape_index").coerceIn(0, points.size - 1),
                m.optDouble("time", 0.0), m.optInt("roundabout_exit_count", 0))
        })
    }

    /** Encoded polyline with six decimals. */
    fun decode(text: String): List<LatLon> {
        val out = ArrayList<LatLon>()
        var i = 0; var lat = 0; var lon = 0
        fun next(): Int {
            var shift = 0; var value = 0
            while (true) {
                val b = text[i++].code - 63
                value = value or ((b and 31) shl shift); shift += 5
                if (b < 32) break
            }
            return if (value and 1 != 0) (value shr 1).inv() else value shr 1
        }
        while (i < text.length) { lat += next(); lon += next(); out += LatLon(lat / 1e6, lon / 1e6) }
        return out
    }
}
