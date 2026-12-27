// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ui

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object Format {
    fun km(meters: Double) = String.format(Locale.US, if (meters < 100_000) "%.1f km" else "%.0f km", meters / 1000)
    fun one(v: Double) = String.format(Locale.US, "%.1f", v)
    fun two(v: Double) = String.format(Locale.US, "%.2f", v)
    fun whole(v: Double) = String.format(Locale.US, "%,.0f", v)
    fun day(t: Long): String = SimpleDateFormat("EEE d MMM yyyy", Locale.US).format(Date(t))
    fun time(t: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(t))
    fun length(ms: Long): String { val m = Math.round(ms / 60_000.0); return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min" }
    fun number(s: String): Double? = s.replace(",", ".").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
    fun monthStart(now: Long): Long = Calendar.getInstance().apply {
        timeInMillis = now; set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
