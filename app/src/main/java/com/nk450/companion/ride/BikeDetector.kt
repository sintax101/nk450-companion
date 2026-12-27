// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ride

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.core.content.IntentCompat
import com.nk450.companion.AppLog
import com.nk450.companion.MainActivity
import com.nk450.companion.R

/** Android calls this when a Bluetooth device connects, even while the app is closed. */
class BikeDetector : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val want = context.getSharedPreferences("app", Context.MODE_PRIVATE).getString("bikeBluetooth", null) ?: return
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        if (!device.address.equals(want, ignoreCase = true)) return
        AppLog.log("[AUTO] the bike's Bluetooth connected")
        AutoStart.start(context)
    }
}

object AutoStart {
    /** What still has to be allowed before Android lets the app start by itself. Empty when ready. */
    fun missing(c: Context): List<String> = buildList {
        if (c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED) add("Location: Allow all the time")
        if (!c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)) add("Battery: Unrestricted")
    }

    fun start(c: Context) {
        val prefs = c.getSharedPreferences("app", Context.MODE_PRIVATE)
        if (RideService.instance?.wantsDash == true) return AppLog.log("[AUTO] already running")
        val missing = missing(c)
        if (missing.isEmpty()) try {
            c.startForegroundService(Intent(c, RideService::class.java).putExtra(RideService.EXTRA_QR, prefs.getString("qr", null))
                .putExtra(RideService.EXTRA_AUTO, true))
            return
        } catch (e: IllegalStateException) { AppLog.log("[AUTO] Android refused the start: ${e.message}") }
        else AppLog.log("[AUTO] not allowed yet: $missing")
        askToTap(c)
    }

    /** A tap on a notification is always allowed to start the ride. */
    private fun askToTap(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("bike", "Bike detected", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java).setAction(MainActivity.ACTION_CONNECT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(2, Notification.Builder(c, "bike").setSmallIcon(R.drawable.ic_stat).setContentTitle("Your bike is on")
            .setContentText("Tap to show the map on the dash").setContentIntent(open).setAutoCancel(true).build())
    }
}
