// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ride

import com.nk450.companion.map.LatLon
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.Pose

/** Where trips are written. */
interface TripLog {
    fun begin(time: Long, battery: Int): Long
    fun point(trip: Long, time: Long, at: LatLon, mps: Double)
    fun update(trip: Long, time: Long, meters: Double, movingMs: Long, maxMps: Double, battery: Int, charged: Boolean, dash: Boolean)
    fun delete(trip: Long)
}

/**
 * Starts a trip when the bike really moves and ends it after ten minutes without movement.
 * Every point is saved at once, so a crash or an empty battery loses seconds, not the trip.
 */
class TripRecorder(private val log: TripLog, private val battery: () -> Int, private val charging: () -> Boolean, private val dash: () -> Boolean) {
    private var trip = 0L
    private var quick = 0
    private var last: LatLon? = null
    private var lastTime = 0L
    private var lastSaved: LatLon? = null
    private var movedAt = 0L
    private var savedAt = 0L
    private var maxMps = 0.0
    private var lastMps = 0.0
    private var charged = false
    private var withDash = false
    private var movingMs = 0L
    @Volatile var meters = 0.0
        private set
    val recording get() = trip != 0L

    /** [now] is wall clock time. Returns true when this fix ended a trip. */
    fun fix(p: Pose, now: Long): Boolean {
        if (p.accuracyM > 40) return tick(now)
        if (!recording) {
            quick = if (p.speedMps > 2.2) quick + 1 else 0
            if (quick < 3) { if (quick == 0) { last = p.at; lastTime = now }; return false }
            quick = 0
            trip = log.begin(now, battery()); meters = 0.0; movingMs = 0; maxMps = 0.0; charged = false; withDash = false; savedAt = now; movedAt = now
            val from = last?.takeIf { now - lastTime < 30_000 } ?: p.at
            if (from !== last) lastTime = now
            last = from; lastSaved = from
            log.point(trip, now, from, 0.0)
        }
        val from = last ?: p.at
        val step = MapMath.distance(from, p.at)
        val dt = (now - lastTime).coerceAtLeast(1)
        // A jump no motorcycle can make is a GPS error. Keep the old place until the position settles.
        if (step / (dt / 1000.0) > 75) return tick(now)
        if (p.speedMps > 0.8 && step >= 5) {
            meters += step; if (dt < 20_000) movingMs += dt
            last = p.at; lastTime = now; movedAt = now
            // One wrong reading must not become the top speed, so two in a row have to agree.
            maxMps = maxOf(maxMps, minOf(p.speedMps, lastMps))
            if (lastSaved?.let { MapMath.distance(it, p.at) >= 10 } != false) { log.point(trip, now, p.at, p.speedMps); lastSaved = p.at }
        } else if (p.speedMps <= 0.8) lastTime = now
        lastMps = p.speedMps
        charged = charged || charging(); withDash = withDash || dash()
        if (now - savedAt > 10_000) { savedAt = now; save(now) }
        return tick(now)
    }

    /** Ends the trip when nothing moved for a long time, also when GPS went silent. */
    fun tick(now: Long): Boolean = if (recording && now - movedAt > PAUSE_MS) finish() else false

    /** Ends the current trip at the last moment of movement. True if a trip was kept. */
    fun finish(): Boolean {
        if (!recording) return false
        val keep = meters >= MIN_TRIP_M
        if (keep) save(movedAt) else log.delete(trip)
        trip = 0; quick = 0; meters = 0.0; last = null
        return keep
    }

    private fun save(time: Long) = log.update(trip, time, meters, movingMs, maxMps, battery(), charged, withDash)

    companion object {
        const val MIN_TRIP_M = 200.0
        const val PAUSE_MS = 10 * 60_000L
    }
}
