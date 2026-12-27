// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import android.graphics.Canvas

/**
 * Something that can draw the picture for the dash. The video encoder and the dash link only ever see
 * the finished picture, so they do not know or care which map drew it.
 */
interface DashMap {
    /** Current zoom, for the log. */
    val zoom: Double
    /** Called about ten times a second on the video thread, also with the phone locked. Must include the map's own credit. */
    fun draw(c: Canvas, w: Int, h: Int, s: MapState, nowMs: Long)
}

/** The maps that can be asked for on the dash. */
enum class DashMapKind { OWN, GOOGLE }

object DashMaps {
    /**
     * The map to really use. Google's map needs both written authorization from Google and an
     * implementation. There is neither today, so the answer is always our own map.
     * See docs/google-maps-tft.md.
     */
    fun choose(wanted: DashMapKind, authorized: Boolean, implemented: Set<DashMapKind> = IMPLEMENTED): DashMapKind =
        if (wanted == DashMapKind.GOOGLE && authorized && DashMapKind.GOOGLE in implemented) DashMapKind.GOOGLE else DashMapKind.OWN

    /** Google is left out on purpose until it is authorized. */
    val IMPLEMENTED = setOf(DashMapKind.OWN)
}
