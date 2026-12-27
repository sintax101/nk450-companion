// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ui

import android.view.View
import com.nk450.companion.MainActivity
import com.nk450.companion.data.Fill
import com.nk450.companion.data.Fuel
import com.nk450.companion.data.RideDb
import com.nk450.companion.data.Task
import com.nk450.companion.data.Upkeep

class BikePage(private val a: MainActivity) {
    private val db = RideDb.get(a)
    private var questioned = 0.0
    private fun again() = a.reload(this)

    fun build(): View = Page(a).apply {
        title("My 450NK")
        val odo = db.odometerKm()
        val fuel = Fuel(db.fills())
        card(if (odo == null) "Set your odometer" else "Odometer: ${Format.whole(odo)} km",
            if (odo == null) "Tap to type the reading from your dash. Recorded trips are added to it." else "Estimated from your trips. Tap to correct it.") { askOdometer() }

        heading("Maintenance")
        for (t in db.tasks()) {
            val u = Upkeep(t, odo, System.currentTimeMillis())
            card(t.name, u.words(), if (u.due) Ink.warn else if (u.soon) Ink.accent else android.graphics.Color.WHITE) { taskMenu(t) }
        }
        button("Add a maintenance reminder") { askTask(null) }

        heading("Fuel")
        val kml = fuel.kmPerLiter
        val lines = buildList {
            fuel.costPerKm?.let { add("Cost: ${Format.two(it)} per km") }
            if (odo != null) fuel.rangeKm(odo, db.tankLiters)?.let { add("Estimated range left: ${Format.whole(it)} km") }
            if (kml == null) add("Add two full tanks to see your fuel use.")
            else if (db.tankLiters == null) add("Set your tank size to see the range left.")
        }
        card(if (kml == null) "Fuel use: not known yet" else "${Format.one(kml)} km per liter (${Format.one(100 / kml)} L/100 km)", lines.joinToString("\n"))
        button("Add a fill-up", main = true) { askFill() }
        button(db.tankLiters?.let { "Tank size: ${Format.one(it)} liters" } ?: "Set tank size") { askTank() }
        for (f in fuel.fills.asReversed().take(30)) {
            val use = fuel.kmPerLiterAt(f)?.let { ", ${Format.one(it)} km/L" }.orEmpty()
            card("${Format.two(f.liters)} L at ${Format.whole(f.odoKm)} km$use", Format.day(f.time) + (if (f.cost > 0) ", ${Format.two(f.cost)}" else "") + if (f.full) "" else ", not full") {
                a.ask("Delete this fill-up?", "${Format.two(f.liters)} L on ${Format.day(f.time)}", "Delete") { db.deleteFill(f.id); again() }
            }
        }
    }

    private fun taskMenu(t: Task) = android.app.AlertDialog.Builder(a).setTitle(t.name)
        .setItems(arrayOf("I did this now", "Change", "Delete")) { _, i ->
            when (i) {
                0 -> { db.saveTask(t.copy(lastKm = db.odometerKm() ?: t.lastKm, lastTime = System.currentTimeMillis())); again() }
                1 -> askTask(t)
                else -> { db.deleteTask(t.id); again() }
            }
        }.setNegativeButton("Cancel", null).show()

    private fun askTask(t: Task?) = a.form(if (t == null) "New reminder" else "Change reminder", listOf(
        Field("What, for example Chain lube or Engine oil", t?.name.orEmpty(), number = false),
        Field("Every how many km (0 for never)", t?.everyKm?.toString().orEmpty()),
        Field("Every how many days (0 for never)", t?.everyDays?.toString().orEmpty()),
        Field("Last done at odometer, km", (t?.lastKm ?: db.odometerKm())?.let { Math.round(it).toString() }.orEmpty())),
        note = "Take the intervals from your owner's manual.") { v, _ ->
        val km = if (v[1].isEmpty()) 0.0 else Format.number(v[1]) ?: return@form "Type the km as a number"
        val days = if (v[2].isEmpty()) 0.0 else Format.number(v[2]) ?: return@form "Type the days as a number"
        val last = if (v[3].isEmpty()) 0.0 else Format.number(v[3]) ?: return@form "Type the odometer as a number"
        if (v[0].isEmpty()) return@form "Type a name"
        if (km < 1 && days < 1) return@form "Set km, days or both"
        if (km > 100_000 || days > 3_650) return@form "That interval is too long"
        db.saveTask(Task(t?.id ?: 0, v[0], km.toInt(), days.toInt(), last, t?.lastTime ?: System.currentTimeMillis())); again(); null
    }

    private fun askOdometer() = a.form("Odometer", listOf(Field("Reading on the dash, km", db.odometerKm()?.let { Math.round(it).toString() }.orEmpty()))) { v, _ ->
        val km = Format.number(v[0])?.takeIf { it < 500_000 } ?: return@form "Type the reading in km"
        db.setOdometer(km); again(); null
    }

    private fun askTank() = a.form("Tank size", listOf(Field("Liters", db.tankLiters?.let(Format::one).orEmpty())),
        note = "Use the capacity printed in your owner's manual. The range is an estimate, so always trust the fuel gauge.") { v, _ ->
        val l = Format.number(v[0])
        if (l == null || l < 1 || l > 50) return@form "Type the tank size in liters"
        db.tankLiters = l; again(); null
    }

    private fun askFill() = a.form("Add a fill-up", listOf(Field("Odometer, km", db.odometerKm()?.let { Math.round(it).toString() }.orEmpty()),
        Field("Liters"), Field("Total price (optional)")), check = "I filled the tank to the top") { v, full ->
        val km = Format.number(v[0])?.takeIf { it < 500_000 } ?: return@form "Type the odometer reading in km"
        val liters = Format.number(v[1])
        if (liters == null || liters <= 0 || liters > 50) return@form "Type how many liters you added"
        val cost = if (v[2].isEmpty()) 0.0 else Format.number(v[2]) ?: return@form "Type the price as a number"
        if (db.fills().any { it.odoKm >= km }) return@form "The odometer must be higher than at your last fill-up"
        val since = db.fills().maxOfOrNull { it.odoKm }?.let { km - it }
        if (since != null && since > 1_500 && questioned != km) {
            questioned = km
            return@form "That is ${Format.whole(since)} km since your last fill-up. Tap Save again if it is right."
        }
        db.addFill(Fill(0, System.currentTimeMillis(), km, liters, cost, full))
        db.setOdometer(km); again(); null
    }
}
