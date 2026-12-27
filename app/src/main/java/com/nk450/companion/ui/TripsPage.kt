// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ui

import android.content.Intent
import android.net.Uri
import android.view.View
import com.nk450.companion.AppLog
import com.nk450.companion.MainActivity
import com.nk450.companion.data.RideDb
import com.nk450.companion.map.PlaceSearch
import com.nk450.companion.ride.RideService
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class TripsPage(private val a: MainActivity) {
    fun build(): View = Page(a).apply {
        title("Trips")
        val db = RideDb.get(a)
        val trips = db.trips()
        val month = trips.filter { it.start >= Format.monthStart(System.currentTimeMillis()) }
        val spent = db.fills().filter { it.time >= Format.monthStart(System.currentTimeMillis()) }.sumOf { it.cost }
        card("This month: ${Format.km(month.sumOf { it.meters })}",
            "${month.size} ${if (month.size == 1) "trip" else "trips"}, ${Format.length(month.sumOf { it.movingMs })} riding" + if (spent > 0) "\nFuel: ${Format.whole(spent)}" else "")
        val parked = a.prefs.getString("parked", null)?.split("|")
        if (parked != null) card("Where I parked", "${Format.day(parked[2].toLong())}, ${Format.time(parked[2].toLong())}. Tap to open it in your map app.") {
            a.open(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${parked[0]},${parked[1]}(My 450NK)")), "No map app found")
        }
        RideService.instance?.tripMeters?.let { card("Recording now", Format.km(it) + " so far", Ink.accent) }
        heading("History")
        if (trips.isEmpty()) label(15f, Ink.soft, "No trips yet. Recording starts by itself when you ride with the app running, and ends after 10 minutes without movement.")
        for (t in trips) {
            val where = if (t.from != null) "${t.from} to ${t.to}" else "Tap to see the route"
            card("${Format.km(t.meters)}, ${Format.length(t.movingMs)} riding", "${Format.day(t.start)}, ${Format.time(t.start)} to ${Format.time(t.end)}\n$where") {
                a.startActivity(Intent(a, TripActivity::class.java).putExtra("trip", t.id))
            }
        }
        // Names are looked up here and not while riding.
        val nameless = trips.filter { it.from == null }.take(5)
        if (nameless.isNotEmpty() && a.prefs.getBoolean("names", true) && busy.compareAndSet(false, true)) thread {
            var named = 0
            try {
                for (t in nameless) {
                    val p = db.points(t.id); if (p.isEmpty()) continue
                    val open = { u: java.net.URL -> RideService.instance?.open(u) ?: u.openConnection() }
                    db.nameTrip(t.id, PlaceSearch.nameOf(p.first().at, open), PlaceSearch.nameOf(p.last().at, open)); named++
                }
            } catch (e: IOException) { AppLog.log("[TRIP] names not available: ${e.javaClass.simpleName}") }
            catch (e: org.json.JSONException) { AppLog.log("[TRIP] names not readable") }
            finally { busy.set(false) }
            if (named > 0) a.runOnUiThread { a.reload(this@TripsPage) }
        }
    }

    private companion object { val busy = AtomicBoolean() }
}
