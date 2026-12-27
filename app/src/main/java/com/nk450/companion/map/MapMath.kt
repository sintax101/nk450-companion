// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

data class LatLon(val lat: Double, val lon: Double)

object MapMath {
    const val TILE = 256
    private const val EARTH_M = 6_371_000.0

    /** Web Mercator pixel position at a zoom level. */
    fun worldX(lon: Double, zoom: Int): Double = (lon + 180.0) / 360.0 * TILE * (1 shl zoom)
    fun worldY(lat: Double, zoom: Int): Double {
        val r = Math.toRadians(lat.coerceIn(-85.05, 85.05))
        return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * TILE * (1 shl zoom)
    }

    fun move(p: LatLon, bearingDeg: Double, meters: Double): LatLon {
        val d = meters / EARTH_M
        val b = Math.toRadians(bearingDeg); val la = Math.toRadians(p.lat); val lo = Math.toRadians(p.lon)
        val la2 = asin(sin(la) * cos(d) + cos(la) * sin(d) * cos(b))
        val lo2 = lo + atan2(sin(b) * sin(d) * cos(la), cos(d) - sin(la) * sin(la2))
        return LatLon(Math.toDegrees(la2), Math.toDegrees(lo2))
    }

    fun distance(a: LatLon, b: LatLon): Double {
        val dLa = Math.toRadians(b.lat - a.lat); val dLo = Math.toRadians(b.lon - a.lon)
        val h = sin(dLa / 2).let { it * it } +
            cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLo / 2).let { it * it }
        return 2 * EARTH_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Signed shortest turn from one bearing to another, -180..180. */
    fun turn(from: Double, to: Double): Double = ((to - from + 540.0) % 360.0 + 360.0) % 360.0 - 180.0
}

data class Pose(
    val at: LatLon,
    val bearing: Double,
    val speedMps: Double,
    val timeMs: Long,
    val accuracyM: Float,
)

/** Turns one-per-second GPS fixes into smooth movement. */
class Camera {
    private var heading: Double? = null

    /** Position moves on along the last heading for at most 1.5 s, so lost GPS never drifts away. */
    fun view(pose: Pose, nowMs: Long): Pair<LatLon, Double> {
        val dt = (nowMs - pose.timeMs).coerceIn(0, 1_500) / 1000.0
        val at = if (pose.speedMps > 0.8) MapMath.move(pose.at, pose.bearing, pose.speedMps * dt) else pose.at
        val h = heading
        val next = if (h == null) pose.bearing else (h + MapMath.turn(h, pose.bearing) * 0.25 + 360) % 360
        heading = next
        return at to next
    }
}
