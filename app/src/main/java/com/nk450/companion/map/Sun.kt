// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/** Works out from place and time whether it is dark, so night colours need no internet or light sensor. */
object Sun {
    /** Height of the sun above the horizon in degrees, accurate to about one degree. */
    fun height(at: LatLon, utcMs: Long): Double {
        val d = utcMs / 86_400_000.0 - 10_957.5 // days since noon on 1 January 2000
        val g = Math.toRadians(357.529 + 0.98560028 * d)
        val l = Math.toRadians(280.459 + 0.98564736 * d + 1.915 * sin(g) + 0.020 * sin(2 * g))
        val tilt = Math.toRadians(23.439 - 0.00000036 * d)
        val decl = asin(sin(tilt) * sin(l))
        val ra = Math.atan2(cos(tilt) * sin(l), cos(l))
        val sidereal = Math.toRadians((280.46061837 + 360.98564736629 * d + at.lon) % 360)
        val lat = Math.toRadians(at.lat)
        return Math.toDegrees(asin(sin(lat) * sin(decl) + cos(lat) * cos(decl) * cos(sidereal - ra)))
    }
    fun isDark(at: LatLon, utcMs: Long) = height(at, utcMs) < -1.5
}
