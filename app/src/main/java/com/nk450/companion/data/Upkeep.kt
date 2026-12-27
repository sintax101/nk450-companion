// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.data

/** How long until a maintenance job is due. Negative values mean it is late. */
class Upkeep(task: Task, odoKm: Double?, now: Long) {
    val kmLeft: Double? = if (task.everyKm > 0 && odoKm != null) task.lastKm + task.everyKm - odoKm else null
    val daysLeft: Long? = if (task.everyDays > 0) Math.floorDiv(task.lastTime + task.everyDays * DAY - now, DAY) else null
    val due = (kmLeft ?: 1.0) <= 0 || (daysLeft ?: 1) <= 0
    val soon = !due && ((kmLeft ?: 1e9) < 100 || (daysLeft ?: 999) < 7)
    fun words(): String = when {
        kmLeft == null && daysLeft == null -> "Set your odometer to follow this"
        else -> listOfNotNull(kmLeft?.let { if (it <= 0) "${Math.round(-it)} km late" else "${Math.round(it)} km left" },
            daysLeft?.let { if (it <= 0) "${-it} days late" else "$it days left" }).joinToString(", ")
    }
    private companion object { const val DAY = 86_400_000L }
}
