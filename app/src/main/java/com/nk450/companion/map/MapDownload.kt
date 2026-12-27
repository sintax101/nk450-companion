// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import com.nk450.companion.AppLog
import com.nk450.companion.MainActivity
import com.nk450.companion.R
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.reader.header.MapFileException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Downloads the map file, continues after interruptions, and uses it only when it is complete and readable. */
class MapDownload : Service() {
    @Volatile private var stopped = false
    private var wake: PowerManager.WakeLock? = null
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i == null || i.action == STOP) { stopSelf(); return START_NOT_STICKY }
        startForeground(3, note("Starting"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (running) return START_NOT_STICKY
        running = true
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NK450:map").apply { acquire(3 * 3600_000L) }
        val metered = i.getBooleanExtra(MOBILE, false)
        thread(name = "map-download") {
            try { run(metered) } catch (_: InterruptedException) { /* stopping */ } finally { running = false; stopSelf() }
        }
        return START_NOT_STICKY
    }

    private var address = FAST

    private fun run(metered: Boolean) {
        AppLog.log("[MAP] download started")
        var failures = 0
        while (!stopped && failures < 60) {
            val net = network(metered)
            if (net == null) { status = if (metered) "Waiting for internet" else "Waiting for Wi-Fi"; failures++; Thread.sleep(5_000); continue }
            try {
                val before = part(this).length()
                val all = fetch(net)
                if (stopped) return
                if (part(this).length() == all) { finish(); return }
                if (part(this).length() > before) failures = 0
            } catch (e: IOException) {
                AppLog.log("[MAP] download interrupted at ${part(this).length()}: ${e.message}")
                failures++; status = "Connection lost, trying again"
                if (failures == 5 && address == FAST) { address = ORIGINAL; AppLog.log("[MAP] using the original server") }
                Thread.sleep(3_000)
            }
        }
        if (!stopped) { status = "The download did not finish. Tap Download to continue where it stopped."; AppLog.log("[MAP] download gave up") }
    }

    private fun network(metered: Boolean): Network? {
        val cm = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION") // the replacement needs a callback for a question that is asked once per attempt
        return cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.let { n to it } }
            .filter { (_, c) -> c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                (metered || c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) }
            .sortedByDescending { (_, c) -> c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }.firstOrNull()?.first
    }

    /** Appends to the part file and returns the size of the complete file. */
    private fun fetch(net: Network): Long {
        val file = part(this)
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        val have = file.length()
        val c = net.openConnection(URL(address)) as HttpURLConnection
        try {
            c.connectTimeout = 20_000; c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", TileStore.USER_AGENT)
            c.setRequestProperty("Accept-Encoding", "identity")
            // If the server has a newer map by now, it answers with the whole file instead of the rest.
            val tag = prefs.getString("mapTag", null)
            if (have > 0 && tag != null) { c.setRequestProperty("Range", "bytes=$have-"); c.setRequestProperty("If-Range", tag) }
            val code = c.responseCode
            if (code == 416) { file.delete(); throw IOException("starting again") }
            if (code != 200 && code != 206) throw IOException("server answered $code")
            val start = if (code == 206) have else 0L
            val all = start + c.contentLengthLong
            if (c.contentLengthLong <= 0) throw IOException("unknown size")
            if (filesDir.usableSpace < all - start + 50_000_000) { stopped = true; status = "Not enough free space. ${all / 1_000_000} MB is needed."; return all }
            prefs.edit().putString("mapTag", c.getHeaderField("ETag")).apply()
            FileOutputStream(file, code == 206).use { out ->
                val buffer = ByteArray(128 * 1024); var done = start; var shown = -1L
                c.inputStream.use { input ->
                    while (!stopped) {
                        val n = input.read(buffer); if (n < 0) break
                        out.write(buffer, 0, n); done += n
                        val percent = done * 100 / all
                        if (percent != shown) { shown = percent; show("Downloading: $percent% of ${all / 1_000_000} MB") }
                    }
                }
                out.fd.sync()
            }
            return all
        } finally { c.disconnect() }
    }

    private fun finish() {
        val file = part(this)
        try { MapFile(file).close() } catch (e: MapFileException) {
            AppLog.log("[MAP] bad download: ${e.message}"); file.delete(); status = "The download was damaged. Please try again."; return
        }
        if (!file.renameTo(OfflineMap.file(this))) { status = "The map could not be saved"; AppLog.log("[MAP] rename failed"); return }
        status = null
        AppLog.log("[MAP] offline map ready, ${OfflineMap.file(this).length()} bytes")
        com.nk450.companion.ride.RideService.instance?.reopenMap()
    }

    private fun show(s: String) { status = s; getSystemService(NotificationManager::class.java).notify(3, note(s)) }
    private fun note(s: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("map", "Map download", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 4, Intent(this, MapDownload::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "map").setSmallIcon(R.drawable.ic_stat).setContentTitle("Philippines map").setContentText(s).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true).addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
    }

    /** Android allows this kind of work for a limited time per day. The rest continues with the next tap. */
    override fun onTimeout(startId: Int, type: Int) { status = "Paused by Android. Tap Download to continue."; stopSelf() }
    override fun onDestroy() {
        if (running && status?.startsWith("Downloading") == true) status = "Stopped. Tap Download to continue."
        stopped = true; wake?.let { if (it.isHeld) it.release() }; super.onDestroy()
    }

    companion object {
        /** A copy of the map on GitHub, which is much faster. The original server is the reserve. */
        private const val FAST = "https://github.com/sintax101/nk450-companion/releases/download/offline-map/philippines.map"
        private const val ORIGINAL = "https://download.mapsforge.org/maps/v5/asia/philippines.map"
        private const val STOP = "stop"; private const val MOBILE = "mobile"
        @Volatile private var running = false
        /** What to show to the rider, or null when nothing is going on. */
        @Volatile var status: String? = null
            private set
        private fun part(c: Context) = File(c.filesDir, "philippines.part")
        fun start(c: Context, mobileData: Boolean) {
            status = "Starting"
            c.startForegroundService(Intent(c, MapDownload::class.java).putExtra(MOBILE, mobileData))
        }
    }
}
