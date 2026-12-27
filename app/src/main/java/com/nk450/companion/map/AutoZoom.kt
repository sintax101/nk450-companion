// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import kotlin.math.cos
import kotlin.math.log2

/**
 * Picks how close the map is. Slow riding zooms in, fast riding zooms out to show more road ahead.
 * A far destination widens the view a little, and the last stretch zooms in until arrival.
 */
class AutoZoom {
    private var level: Double? = null
    private var last = 0L

    /** Moves gradually, so the picture never jumps. */
    fun next(target: Double, nowMs: Long): Double {
        val old = level
        val dt = (nowMs - last).coerceIn(0, 1_000) / 1000.0
        last = nowMs
        val new = if (old == null) target else {
            val step = (target - old) * (1 - Math.pow(0.35, dt))
            old + step.coerceIn(-0.6 * dt, 0.6 * dt)
        }
        level = new
        return new
    }

    companion object {
        const val MIN = 14.5
        const val MAX = 18.2
        private const val TURN = 17.8
        private val BY_SPEED = listOf(10.0 to 17.8, 40.0 to 16.6, 60.0 to 16.1, 80.0 to 15.6, 110.0 to 15.1)

        fun forSpeed(kmh: Double): Double {
            if (kmh <= BY_SPEED.first().first) return BY_SPEED.first().second
            for ((a, b) in BY_SPEED.zipWithNext()) if (kmh <= b.first)
                return a.second + (b.second - a.second) * (kmh - a.first) / (b.first - a.first)
            return BY_SPEED.last().second
        }

        /** Zoom at which [meters] fills [pixels] of the picture. */
        fun toFit(meters: Double, pixels: Double, lat: Double): Double =
            log2(156_543.034 * cos(Math.toRadians(lat)) * pixels / meters.coerceAtLeast(1.0))

        fun target(kmh: Double, metersToGo: Double?, pixelsAhead: Double, lat: Double): Double {
            val speed = forSpeed(kmh)
            val zoom = if (metersToGo == null) speed else {
                val fit = toFit(metersToGo, pixelsAhead, lat)
                if (fit >= speed) fit else speed - minOf(1.0, (speed - fit) * 0.25)
            }
            return zoom.coerceIn(MIN, MAX)
        }

        /** On a route: the coming turn pulls the view in, a long way to go pushes it out a little. */
        fun onRoute(kmh: Double, toTurn: Double, metersLeft: Double, pixelsAhead: Double, lat: Double): Double {
            val near = toFit(toTurn, pixelsAhead, lat)
            return if (near >= forSpeed(kmh)) near.coerceIn(MIN, TURN) else target(kmh, metersLeft, pixelsAhead, lat).coerceAtMost(TURN)
        }

        /** Keeps the current tile level until it would look too coarse or too small. */
        fun tileLevel(current: Int?, zoom: Double): Int =
            if (current != null && zoom - current in -0.05..1.35) current
            else Math.round(zoom - 0.6).toInt().coerceIn(1, 19)

    }
}
