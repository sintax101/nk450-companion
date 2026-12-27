// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.nav

import com.nk450.companion.map.LatLon
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.Pose
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

data class Progress(
    /** Closest point on the route, its direction and how far away the rider is from it. */
    val onRoute: LatLon,
    val bearing: Double,
    val offMeters: Double,
    val segment: Int,
    val next: Maneuver,
    val toTurn: Double,
    val metersLeft: Double,
    val secondsLeft: Double,
    val arrived: Boolean,
)

/** Follows a route. Knows nothing about screens, so a locked phone changes nothing. */
class Navigator(val route: Route) {
    private var segment = 0
    private var strayFixes = 0
    private var wrongWayFixes = 0
    private var arrived = false

    /** True once the rider has clearly left the route or is going the wrong way along it. */
    val needsNewRoute get() = !arrived && (strayFixes >= 4 || wrongWayFixes >= 5)

    fun update(p: Pose): Progress {
        // Stay near the last position first, so a road that is passed twice does not confuse progress.
        val here = route.along[segment]
        var best = closest(p.at, maxOf(0, segment - 3), here + 400)
        if (best.off > 60) best = closest(p.at, 0, Double.MAX_VALUE)
        segment = best.segment
        val done = route.along[segment] + best.into
        val left = (route.meters - done).coerceAtLeast(0.0)
        if (left < 30 && best.off < 60) arrived = true

        val moving = p.speedMps > 1.5
        if (best.off > maxOf(35.0, p.accuracyM * 1.5)) { if (moving) strayFixes++ } else strayFixes = 0
        val turned = abs(MapMath.turn(best.bearing, p.bearing))
        if (p.speedMps > 3 && turned > 120) wrongWayFixes++ else wrongWayFixes = 0

        val next = route.maneuvers.firstOrNull { it.type !in QUIET && route.along[it.begin] > done + 3 } ?: route.maneuvers.last()
        return Progress(best.point, best.bearing, best.off, segment, next, (route.along[next.begin] - done).coerceAtLeast(0.0),
            left, secondsLeft(done), arrived)
    }

    private fun secondsLeft(done: Double): Double {
        val m = route.maneuvers
        val i = m.indexOfLast { route.along[it.begin] <= done }.coerceAtLeast(0)
        val start = route.along[m[i].begin]
        val end = if (i + 1 < m.size) route.along[m[i + 1].begin] else route.meters
        val part = if (end > start) ((end - done) / (end - start)).coerceIn(0.0, 1.0) else 0.0
        return m[i].seconds * part + m.drop(i + 1).sumOf { it.seconds }
    }

    private class Hit(val segment: Int, val into: Double, val off: Double, val point: LatLon, val bearing: Double)

    private fun closest(at: LatLon, from: Int, untilMeters: Double): Hit {
        val pts = route.points
        val kx = 111_320.0 * cos(Math.toRadians(at.lat)); val ky = 111_320.0
        var hit: Hit? = null
        var i = from.coerceAtMost(pts.size - 2)
        while (i < pts.size - 1 && (hit == null || route.along[i] < untilMeters)) {
            val a = pts[i]; val b = pts[i + 1]
            val ax = (a.lon - at.lon) * kx; val ay = (a.lat - at.lat) * ky
            val dx = (b.lon - a.lon) * kx; val dy = (b.lat - a.lat) * ky
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val off = hypot(ax + dx * t, ay + dy * t)
            if (hit == null || off < hit.off) hit = Hit(i, (route.along[i + 1] - route.along[i]) * t, off,
                LatLon(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t), (Math.toDegrees(atan2(dx, dy)) + 360) % 360)
            i++
        }
        return hit!!
    }

    companion object {
        /** Steps that need no action: start, road name changes, continue, stay straight, roundabout exit. */
        private val QUIET = setOf(0, 1, 2, 3, 7, 8, 22, 27)

        fun words(m: Maneuver): String = when (m.type) {
            4, 5, 6 -> "Arrive"
            9 -> "Slight right"; 10 -> "Turn right"; 11 -> "Sharp right"
            12, 13 -> "U-turn"
            14 -> "Sharp left"; 15 -> "Turn left"; 16 -> "Slight left"
            17 -> "Take the ramp"; 18 -> "Ramp right"; 19 -> "Ramp left"
            20 -> "Exit right"; 21 -> "Exit left"
            23 -> "Keep right"; 24 -> "Keep left"
            25, 37, 38 -> "Merge"
            26 -> if (m.exit > 0) "Exit ${m.exit}" else "Roundabout"
            28, 29 -> "Ferry"
            else -> "Continue"
        }

        /** Arrow direction in degrees, right is positive. */
        fun angle(type: Int): Int = when (type) {
            9, 18, 20, 23, 37 -> 45; 10 -> 90; 11 -> 135; 12 -> 180
            16, 19, 21, 24, 38 -> -45; 15 -> -90; 14 -> -135; 13 -> -180
            else -> 0
        }

        fun distance(m: Double): String = when {
            m < 300 -> "${(m / 10).toInt() * 10} m"
            m < 1_000 -> "${(m / 50).toInt() * 50} m"
            m < 100_000 -> String.format(java.util.Locale.US, "%.1f km", m / 1000)
            else -> "${(m / 1000).toInt()} km"
        }

        fun duration(seconds: Double): String {
            val min = Math.ceil(seconds / 60).toInt()
            return if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
        }
    }
}
