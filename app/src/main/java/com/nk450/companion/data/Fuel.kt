// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.data

/** One visit to the pump. [odoKm] is the odometer reading at that moment. */
data class Fill(val id: Long, val time: Long, val odoKm: Double, val liters: Double, val cost: Double, val full: Boolean)

/** Fuel use worked out from fill-ups. The bike itself does not report fuel to the phone. */
class Fuel(fills: List<Fill>) {
    val fills = fills.sortedBy { it.odoKm }
    private val fullOnes = this.fills.filter { it.full }

    /** Kilometres per litre between two full tanks: everything pumped after the first, up to and including the second. */
    private fun between(a: Fill, b: Fill): Double? {
        val liters = fills.filter { it.odoKm > a.odoKm && it.odoKm <= b.odoKm }.sumOf { it.liters }
        return if (liters > 0 && b.odoKm > a.odoKm) (b.odoKm - a.odoKm) / liters else null
    }

    /** Overall average, or null until there are two full tanks. */
    val kmPerLiter: Double? = if (fullOnes.size < 2) null else between(fullOnes.first(), fullOnes.last())

    fun kmPerLiterAt(f: Fill): Double? {
        if (!f.full) return null
        val before = fullOnes.lastOrNull { it.odoKm < f.odoKm } ?: return null
        return between(before, f)
    }

    /** Fuel cost for each kilometre. Uses only fill-ups that have a price. */
    val costPerKm: Double? = run {
        val priced = this.fills.filter { it.cost > 0 && it.liters > 0 }
        val kml = kmPerLiter
        if (priced.isEmpty() || kml == null) null else priced.sumOf { it.cost } / priced.sumOf { it.liters } / kml
    }

    /** Kilometres left, or null when there is not enough information. */
    fun rangeKm(odoKm: Double, tankLiters: Double?): Double? {
        val kml = kmPerLiter ?: return null
        val tank = tankLiters ?: return null
        val last = fullOnes.lastOrNull() ?: return null
        var liters = tank; var at = last.odoKm
        for (f in fills.filter { it.odoKm > last.odoKm }) {
            liters = minOf(tank, maxOf(0.0, liters - (f.odoKm - at) / kml) + f.liters); at = f.odoKm
        }
        return maxOf(0.0, liters * kml - (odoKm - at))
    }
}
