// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nk450.companion.data.RideDb
import com.nk450.companion.ride.AutoStart
import java.io.ByteArrayOutputStream
import java.io.IOException

class TestBikeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra("google", false)) {
            context.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("googleTest", true).apply()
            return AppLog.log("[GOOGLE] test without a key")
        }
        if (!intent.getBooleanExtra("backup", false)) return AutoStart.start(context)
        // Saves a backup, deletes everything, restores it and compares.
        fun state() = RideDb.get(context).let { listOf(it.trips(), it.fills(), it.tasks(), it.places(), it.odometerKm(), it.trips().sumOf { t -> it.points(t.id).size }) }.toString()
        val before = state()
        val file = ByteArrayOutputStream().also { RideDb.get(context).backup(it) }.toByteArray()
        RideDb.get(context).trips().forEach { RideDb.get(context).delete(it.id) }
        val emptied = state() != before
        val refused = try { RideDb.restore(context, "not a backup".byteInputStream()); false } catch (_: IOException) { true }
        RideDb.restore(context, file.inputStream())
        AppLog.log("[BACKUP] ${file.size} bytes, same after restore: ${emptied && state() == before}, wrong file refused: $refused")
    }
}
