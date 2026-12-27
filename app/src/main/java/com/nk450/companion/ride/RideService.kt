// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ride

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import com.nk450.companion.AppLog
import com.nk450.companion.BuildConfig
import com.nk450.companion.MainActivity
import com.nk450.companion.R
import com.nk450.companion.dash.BikeWifi
import com.nk450.companion.dash.BikeWifiP2p
import com.nk450.companion.dash.DashServer
import com.nk450.companion.dash.FrameSource
import com.nk450.companion.dash.QrData
import com.nk450.companion.data.Fuel
import com.nk450.companion.data.RideDb
import com.nk450.companion.data.Upkeep
import com.nk450.companion.map.DashVideo
import com.nk450.companion.map.LatLon
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.DashMap
import com.nk450.companion.map.DashMapKind
import com.nk450.companion.map.DashMaps
import com.nk450.companion.map.MapRenderer
import com.nk450.companion.map.MapState
import com.nk450.companion.map.Place
import com.nk450.companion.map.Pose
import com.nk450.companion.map.RideNumbers
import com.nk450.companion.map.Sun
import com.nk450.companion.map.TileStore
import com.nk450.companion.nav.Navigator
import com.nk450.companion.nav.NoRouteException
import com.nk450.companion.nav.Progress
import com.nk450.companion.nav.Router

/** Owns everything that must survive a locked phone: position, map drawing, video and the dash link. */
class RideService : Service(), FrameSource {
    private lateinit var worker: HandlerThread
    private lateinit var handler: Handler
    private lateinit var tiles: TileStore
    private lateinit var renderer: DashMap
    private lateinit var wifi: BikeWifi
    private lateinit var server: DashServer
    private lateinit var locations: LocationManager
    private var wakeLock: PowerManager.WakeLock? = null
    private val wifiLocks = ArrayList<WifiManager.WifiLock>()
    private val videoLock = Any()
    private var video: DashVideo? = null
    private var canvas = 800 to 384
    @Volatile private var pose: Pose? = null
    @Volatile private var track: List<LatLon> = emptyList()
    @Volatile private var lastDrawn = 0L
    @Volatile private var lastSent = 0L
    private var restarts = 0
    private val routeWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var navigator: Navigator? = null
    @Volatile var progress: Progress? = null
        private set
    @Volatile private var routeNote: String? = null
    private var routing = false
    private var nextTry = 0L
    private var arrivedAt = 0L
    val report = ScreenOffReport()
    private lateinit var db: RideDb
    private lateinit var trips: TripRecorder
    /** True when this ride was started for the dash, so it keeps looking for it. */
    @Volatile var wantsDash = false
        private set
    private var activeAt = 0L
    @Volatile private var rangeKm: Double? = null
    val tripMeters get() = if (trips.recording) trips.meters else null

    private val gps = LocationListener { onLocation(it) }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val now = SystemClock.elapsedRealtime()
            if (i.action == Intent.ACTION_SCREEN_OFF) {
                AppLog.log("[TEST] screen off"); report.screenOff(now)
            } else report.screenOn(now, dashConnected())?.let { r ->
                r.lines().forEach { AppLog.log("[TEST] $it") }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        worker = HandlerThread("ride").apply { start() }
        handler = Handler(worker.looper)
        tiles = TileStore(this, AppLog::log)
        val kind = DashMaps.choose(DashMapKind.OWN, BuildConfig.GOOGLE_MAPS_TFT_AUTHORIZED)
        renderer = when (kind) {
            DashMapKind.OWN -> MapRenderer(tiles)
            DashMapKind.GOOGLE -> error("Google Maps for the dash is not implemented")
        }
        AppLog.log("[MAP] dash map: $kind, Google authorized: ${BuildConfig.GOOGLE_MAPS_TFT_AUTHORIZED}")
        db = RideDb.get(this)
        db.tidy()
        loadGoal(this)
        power = getSystemService(BatteryManager::class.java)
        handlebar = Handlebar(this, handler) { when (it) { Handlebar.Button.UP -> zoom(1); Handlebar.Button.DOWN -> zoom(-1); Handlebar.Button.ENTER -> nextScreen() } }
        trips = TripRecorder(db, { power.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }, { power.isCharging }, ::dashConnected)
        wifi = BikeWifi(this, AppLog::log)
        server = DashServer(this, this, AppLog::log) { status = it }
        locations = getSystemService(LocationManager::class.java)
        registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) },
            RECEIVER_NOT_EXPORTED)
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: SecurityException) {
            AppLog.log("[RIDE] Android refused to start: ${e.message}"); stopSelf(); return START_NOT_STICKY
        }
        holdLocks()
        pose = null; track = emptyList(); restarts = 0
        val now = SystemClock.elapsedRealtime()
        lastDrawn = now
        handler.removeCallbacksAndMessages(null)
        routing = false
        handler.post { restartRoute() }
        locations.removeUpdates(gps)
        startGps()
        startVideo(canvas.first, canvas.second)
        val qr = intent.getStringExtra(EXTRA_QR)?.let(QrData::parse)
        wantsDash = qr != null
        activeAt = now
        if (qr != null) connect(qr) else {
            disconnect()
            status = "Running on the phone, dash not connected"
        }
        handler.postDelayed(watchdog, 2_000)
        useHandlebar(getSharedPreferences("app", MODE_PRIVATE).getBoolean("handlebar", false))
        handler.post {
            val odo = db.odometerKm()
            val due = db.tasks().filter { Upkeep(it, odo, System.currentTimeMillis()).due }
            upkeep = if (due.isEmpty()) null else if (due.size == 1) "DUE: ${due[0].name.take(16)}" else "${due.size} JOBS DUE"
            upkeepUntil = SystemClock.elapsedRealtime() + 60_000
        }
        AppLog.log("[RIDE] started dash=${qr != null} auto=${intent.getBooleanExtra(EXTRA_AUTO, false)}")
        return START_NOT_STICKY
    }

    // ---- dash link ----

    private fun connect(qr: QrData) {
        disconnect()
        status = "Joining the dash Wi-Fi"
        AppLog.log("[WIFI] $qr")
        if (!qr.preferP2p) return joinAccessPoint(qr)
        BikeWifiP2p.connect(this, qr,
            onConnected = { own, bike -> handler.post { server.start(null, own, bike) } },
            onFailed = { why ->
                AppLog.log("[WIFI] Wi-Fi Direct failed ($why), trying a normal join")
                handler.post { BikeWifiP2p.stop(AppLog::log); joinAccessPoint(qr) }
            },
            log = AppLog::log, timeoutMs = 20_000)
    }

    private fun joinAccessPoint(qr: QrData) = wifi.join(qr,
        onJoined = { n -> handler.postDelayed({ server.start(n, null, null) }, 500) },
        onLost = { status = "Dash Wi-Fi lost, waiting for it"; handler.post { server.stop() } })

    private fun disconnect() { server.stop(); wifi.leave(); BikeWifiP2p.stop(AppLog::log) }

    fun dashConnected() = SystemClock.elapsedRealtime() - lastSent < 15_000 && lastSent != 0L

    // ---- video ----

    private fun startVideo(w: Int, h: Int) = synchronized(videoLock) {
        video?.stop()
        canvas = w to h
        video = DashVideo(w, h, { c, cw, ch, t -> renderer.draw(c, cw, ch, state(t), t) }, {
            val t = SystemClock.elapsedRealtime(); lastDrawn = t; frames++; report.frameDrawn(t)
        }, AppLog::log).also { it.start() }
    }

    private fun state(now: Long): MapState {
        val p = pose
        return MapState(p, track, headingUp, destination?.at, p != null && now - p.timeMs > 5_000,
            navigator?.route, progress, routeNote, rangeKm?.takeIf { it < LOW_FUEL_KM }?.let { "FUEL ~${it.toInt()} km" } ?: upkeep?.takeIf { now < upkeepUntil },
            isNight(p), if (now < zoomUntil) zoomBy else 0.0, if (rideScreen) RideNumbers(tripMeters ?: 0.0, rangeKm, power.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)) else null)
    }

    // ---- rider's controls, from the handlebar or the phone ----

    private lateinit var power: BatteryManager
    private lateinit var handlebar: Handlebar
    @Volatile private var zoomBy = 0.0
    @Volatile private var zoomUntil = 0L
    @Volatile private var rideScreen = false
    @Volatile private var upkeep: String? = null
    @Volatile private var upkeepUntil = 0L

    /** Moves the zoom for two minutes. After that the automatic zoom is back. */
    fun zoom(steps: Int) {
        val now = SystemClock.elapsedRealtime()
        zoomBy = ((if (now < zoomUntil) zoomBy else 0.0) + steps * 0.7).coerceIn(-2.8, 2.1); zoomUntil = now + 120_000
    }
    fun nextScreen() { rideScreen = !rideScreen; AppLog.log("[KEYS] screen ${if (rideScreen) "ride" else "map"}") }
    fun useHandlebar(on: Boolean) = handler.post { if (on) handlebar.start() else handlebar.stop() }
    fun fuel(at: LatLon, done: (List<Place>) -> Unit) = tiles.fuel(at, done)

    private var nightUntil = 0L
    private var dark = false
    private fun isNight(p: Pose?): Boolean = when (colors) {
        DAY -> false
        NIGHT -> true
        else -> {
            val now = SystemClock.elapsedRealtime()
            if (p != null && now > nightUntil) { nightUntil = now + 60_000; dark = Sun.isDark(p.at, System.currentTimeMillis()) }
            dark
        }
    }

    override fun onCanvas(width: Int, height: Int) {
        if (canvas != width to height) startVideo(width, height)
    }
    override fun onReaderAttached() { synchronized(videoLock) { video }?.onReaderAttached() }
    override fun nextFrame(timeoutMs: Long): ByteArray? {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            synchronized(videoLock) { video }?.nextFrame(250)?.let { return it }
        }
        return null
    }
    override fun onFrameSent() { val t = SystemClock.elapsedRealtime(); lastSent = t; report.frameSent(t) }
    fun open(url: java.net.URL) = tiles.open(url)
    fun reopenMap() = tiles.reopen()
    fun position(): LatLon? = pose?.at
    fun picture(): Bitmap? = synchronized(videoLock) { video }?.copyPicture()

    /** Restarts drawing if frames stop, and logs a summary every 30 seconds. */
    private val watchdog = object : Runnable {
        var ticks = 0
        override fun run() {
            val quiet = SystemClock.elapsedRealtime() - lastDrawn
            val failed = synchronized(videoLock) { video?.failure }
            if (failed != null || quiet > 4_000) {
                restarts++
                AppLog.log("[VIDEO] restart #$restarts: ${failed ?: "no frame for $quiet ms"}")
                try {
                    startVideo(canvas.first, canvas.second)
                    if (dashConnected()) onReaderAttached()
                } catch (e: Exception) { AppLog.log("[VIDEO] restart failed: $e") }
                lastDrawn = SystemClock.elapsedRealtime()
            }
            findRouteIfNeeded()
            housekeeping()
            if (++ticks % 15 == 0) AppLog.log("[RIDE] screenOff=${report.screenIsOff} frames=$frames dash=${dashConnected()} " +
                "fixAge=${pose?.let { SystemClock.elapsedRealtime() - it.timeMs }}ms accuracy=${pose?.accuracyM}m speed=${pose?.let { Math.round(it.speedMps * 3.6) }}km/h zoom=%.1f ".format(java.util.Locale.US, renderer.zoom) +
                "tiles=${tiles.downloaded.get()}/${tiles.failed.get()} failed, ${tiles.drawn.get()} offline")
            handler.postDelayed(this, 2_000)
        }
    }

    /** Ends paused trips, estimates the fuel range and stops by itself when the bike has been off for a while. */
    private fun housekeeping() {
        if (trips.tick(System.currentTimeMillis())) tripEnded()
        if (watchdog.ticks % 15 == 0) rangeKm = try { db.odometerKm()?.let { Fuel(db.fills()).rangeKm(it, db.tankLiters) } }
            catch (e: android.database.SQLException) { AppLog.log("[FUEL] $e"); null }
        val now = SystemClock.elapsedRealtime()
        if (dashConnected() || (pose?.speedMps ?: 0.0) > 1.5) activeAt = now
        val auto = getSharedPreferences("app", MODE_PRIVATE).getString("bikeBluetooth", null) != null
        if (wantsDash && now - activeAt > if (auto) 10 * 60_000 else 60 * 60_000) {
            AppLog.log("[AUTO] bike off and not moving, stopping to save battery"); stopSelf()
        }
    }

    private fun tripEnded() {
        AppLog.log("[TRIP] saved")
        val p = pose ?: return
        getSharedPreferences("app", MODE_PRIVATE).edit()
            .putString("parked", "${p.at.lat}|${p.at.lon}|${System.currentTimeMillis()}").apply()
    }

    // ---- route ----

    private fun restartRoute() {
        navigator = null; progress = null; nextTry = 0; arrivedAt = 0
        routeNote = if (destination == null) null else "Finding route"
        findRouteIfNeeded()
    }

    /** Runs on the worker thread. Asks for a route when there is none or the rider left it. */
    private fun findRouteIfNeeded() {
        val goal = destination ?: return
        val p = pose ?: return
        val now = SystemClock.elapsedRealtime()
        if (routing || now < nextTry || arrivedAt != 0L) return
        val left = navigator?.needsNewRoute == true
        if (navigator != null && !left) return
        // Android can pause updates while parked, so a recent accurate place is good enough to start from.
        if (now - p.timeMs > 10 * 60_000 || p.accuracyM > 100) return
        routing = true
        if (left) { routeNote = "Finding new route"; AppLog.log("[NAV] left the route") }
        val heading = if (p.speedMps > 2) p.bearing.toInt() % 360 else null
        val avoid = avoidExpressways
        routeWorker.execute {
            val result = try { Result.success(Router.find(p.at, heading, goal.at, avoid) { tiles.open(it) }) }
                catch (e: Exception) { Result.failure(e) }
            handler.post {
                routing = false
                if (destination != goal || avoid != avoidExpressways) { restartRoute(); return@post }
                val done = SystemClock.elapsedRealtime()
                result.onSuccess { r ->
                    AppLog.log("[NAV] route ready: %.1f km, %d steps, %d min".format(java.util.Locale.US, r.meters / 1000, r.maneuvers.size, (r.seconds / 60).toInt()))
                    navigator = Navigator(r); routeNote = null; nextTry = done + 15_000
                    pose?.let(::follow)
                }.onFailure { e ->
                    AppLog.log("[NAV] no route: ${e.message ?: e.javaClass.simpleName}")
                    routeNote = if (e is NoRouteException) "No road route found" else "No route, checking internet"
                    nextTry = done + if (e is NoRouteException) 60_000 else 10_000
                }
            }
        }
    }

    private fun follow(p: Pose) {
        val n = navigator ?: return
        val before = progress
        val now = n.update(p)
        progress = now
        if (before != null && before.next !== now.next && !now.arrived) AppLog.log("[NAV] next step type ${now.next.type} in ${now.toTurn.toInt()} m")
        if (now.arrived && arrivedAt == 0L) {
            arrivedAt = SystemClock.elapsedRealtime()
            AppLog.log("[NAV] arrived")
            val goal = destination
            handler.postDelayed({
                if (destination == goal) {
                    // After a stop such as a gas station, the ride goes on to the real destination.
                    val next = afterwards
                    saveGoal(this, next, null)
                    AppLog.log("[NAV] ${if (next == null) "done" else "continuing to the destination"}")
                    navigateTo(next)
                }
            }, 45_000)
        }
        if (n.needsNewRoute) findRouteIfNeeded()
    }

    // ---- position ----

    @SuppressLint("MissingPermission")
    private fun startGps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            AppLog.log("[GPS] precise location is not allowed"); status = "Allow precise location, then start again"; return
        }
        val provider = if (locations.hasProvider(LocationManager.FUSED_PROVIDER)) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER
        val request = LocationRequest.Builder(1_000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(500).build()
        locations.requestLocationUpdates(provider, request, { handler.post(it) }, gps)
        AppLog.log("[GPS] using $provider")
        // Show the last known place at once instead of an empty map while the first fix arrives.
        locations.getLastKnownLocation(provider)?.let { l ->
            pose = Pose(LatLon(l.latitude, l.longitude), l.bearing.toDouble(), 0.0, l.elapsedRealtimeNanos / 1_000_000, l.accuracy)
        }
    }

    private fun onLocation(l: Location) {
        val old = pose
        val fresh = LatLon(l.latitude, l.longitude)
        // Parked: ignore small GPS wobble so the arrow stands still, unless the new fix is clearly better.
        val parked = old != null && l.speed < 0.7f && l.accuracy > old.accuracyM * 0.7f &&
            MapMath.distance(old.at, fresh) < maxOf(5f, l.accuracy)
        val at = if (parked) old!!.at else fresh
        val bearing = if (l.hasBearing() && l.speed > 0.8f) l.bearing.toDouble() else old?.bearing ?: 0.0
        accept(Pose(at, bearing, if (l.hasSpeed()) l.speed.toDouble() else 0.0, l.elapsedRealtimeNanos / 1_000_000,
            if (parked) old!!.accuracyM else l.accuracy))
    }

    private fun accept(p: Pose) {
        val moved = pose?.let { MapMath.distance(it.at, p.at) } ?: 0.0
        pose = p
        val was = trips.recording
        if (trips.fix(p, System.currentTimeMillis())) tripEnded()
        if (!was && trips.recording) AppLog.log("[TRIP] started")
        follow(p)
        if (navigator == null) findRouteIfNeeded()
        report.fix(SystemClock.elapsedRealtime(), moved)
        val last = track.lastOrNull()
        if (p.accuracyM < 40 && (last == null || MapMath.distance(last, p.at) > 8)) track = (track + p.at).takeLast(1_500)
    }

    // ---- power and notification ----

    private fun holdLocks() {
        if (wakeLock == null) wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NK450:ride").apply { setReferenceCounted(false) }
        wakeLock?.acquire(6 * 3600 * 1000L)
        if (wifiLocks.isEmpty()) {
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            // High performance covers the screen-off case. Low latency only acts with the screen on.
            @Suppress("DEPRECATION")
            for (mode in intArrayOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WifiManager.WIFI_MODE_FULL_LOW_LATENCY))
                wifiLocks += wm.createWifiLock(mode, "NK450:$mode").apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("ride", "Ride in progress", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RideService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "ride").setSmallIcon(R.drawable.ic_stat).setContentTitle("NK450 Companion is running")
            .setContentText("Map and position stay active while the phone is locked").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
    }

    override fun onDestroy() {
        instance = null
        status = "Stopped"
        unregisterReceiver(screen)
        locations.removeUpdates(gps)
        handler.removeCallbacksAndMessages(null)
        handler.post { handlebar.stop(); if (trips.finish()) tripEnded() }
        disconnect()
        synchronized(videoLock) { video?.stop(); video = null }
        routeWorker.shutdownNow()
        tiles.close()
        worker.quitSafely()
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLocks.forEach { if (it.isHeld) it.release() }
        AppLog.log("[RIDE] stopped")
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.nk450.companion.STOP"
        const val EXTRA_QR = "qr"
        const val EXTRA_AUTO = "auto"
        private const val LOW_FUEL_KM = 60
        /** Read by the phone screen only. Null when nothing is running. */
        @Volatile var instance: RideService? = null
            private set
        @Volatile var status = "Stopped"
        @Volatile var headingUp = true
        const val AUTO = 0; const val DAY = 1; const val NIGHT = 2
        @Volatile var colors = AUTO
        @Volatile var destination: Place? = null
            private set
        @Volatile var avoidExpressways = false
            private set

        /** Where to go after [destination] when that is only a stop on the way. */
        @Volatile var afterwards: Place? = null
            private set

        private fun write(p: Place?) = p?.let { "${it.at.lat}|${it.at.lon}|${it.name}" }
        private fun read(s: String?): Place? {
            val (lat, lon, name) = s?.split("|", limit = 3)?.takeIf { it.size == 3 } ?: return null
            return Place(name, "", LatLon(lat.toDoubleOrNull() ?: return null, lon.toDoubleOrNull() ?: return null))
        }
        fun saveGoal(c: Context, goal: Place?, then: Place?) =
            c.getSharedPreferences("app", MODE_PRIVATE).edit().putString("goal", write(goal)).putString("then", write(then)).apply()
        /** After Android restarted the app, the last destination is used again. */
        fun loadGoal(c: Context) {
            val prefs = c.getSharedPreferences("app", MODE_PRIVATE)
            if (destination == null) read(prefs.getString("goal", null))?.let { navigateTo(it, read(prefs.getString("then", null))) }
        }

        fun navigateTo(place: Place?, then: Place? = null) { afterwards = then; destination = place; instance?.let { s -> s.handler.post { s.restartRoute() } } }
        fun avoidExpressways(on: Boolean) { avoidExpressways = on; instance?.let { s -> s.handler.post { s.restartRoute() } } }
        @Volatile var frames = 0L
            private set
    }
}
