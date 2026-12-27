// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ride

/** Measures what really happened while the phone screen was off. Times are elapsed milliseconds. */
class ScreenOffReport {
    private class Counter {
        var count = 0; var last = 0L; var longestGap = 0L
        fun begin(t: Long) { count = 0; last = t; longestGap = 0 }
        fun hit(t: Long) { count++; gapTo(t); last = t }
        fun gapTo(t: Long) { longestGap = maxOf(longestGap, t - last) }
    }
    private val drawn = Counter(); private val sent = Counter(); private val fixes = Counter()
    private var offAt: Long? = null
    private var meters = 0.0
    @get:Synchronized var lastResult: String? = null
        private set

    val screenIsOff: Boolean @Synchronized get() = offAt != null

    @Synchronized fun screenOff(t: Long) {
        if (offAt != null) return
        offAt = t; meters = 0.0; drawn.begin(t); sent.begin(t); fixes.begin(t)
    }
    @Synchronized fun frameDrawn(t: Long) { if (offAt != null) drawn.hit(t) }
    @Synchronized fun frameSent(t: Long) { if (offAt != null) sent.hit(t) }
    @Synchronized fun fix(t: Long, movedMeters: Double) { if (offAt != null) { fixes.hit(t); meters += movedMeters } }

    @Synchronized fun screenOn(t: Long, dashConnected: Boolean): String? {
        val start = offAt ?: return null
        listOf(drawn, sent, fixes).forEach { it.gapTo(t) }
        offAt = null
        val s = (t - start) / 1000.0
        if (s < 5) return null
        fun line(name: String, c: Counter) = "$name: ${c.count}, longest gap %.1f s".format(java.util.Locale.US, c.longestGap / 1000.0)
        val gaps = listOfNotNull(drawn, fixes, if (dashConnected) sent else null).maxOf { it.longestGap }
        val verdict = when {
            gaps > MAX_GAP_MS -> "FAILED: something stopped for more than 3 s"
            s < 600 -> "PASSED so far (the full test is 10 minutes)"
            dashConnected -> "PASSED: 10 minutes locked with the dash connected"
            else -> "PASSED on the phone only. Repeat with the dash connected."
        }
        return listOf(
            verdict,
            "Screen off for %d min %02d s".format(java.util.Locale.US, (s / 60).toInt(), (s % 60).toInt()),
            line("Map frames made", drawn),
            if (dashConnected) line("Frames sent to dash", sent) else "Dash: not connected",
            line("Position updates", fixes),
            "Distance moved: ${meters.toInt()} m",
        ).joinToString("\n").also { lastResult = it }
    }

    private companion object { const val MAX_GAP_MS = 3_000L }
}
