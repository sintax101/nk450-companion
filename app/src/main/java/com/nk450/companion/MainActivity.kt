// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.nk450.companion.dash.QrData
import com.nk450.companion.data.RideDb
import com.nk450.companion.map.LatLon
import com.nk450.companion.map.MapDownload
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.OfflineMap
import com.nk450.companion.map.Place
import com.nk450.companion.map.PlaceSearch
import com.nk450.companion.map.Pose
import com.nk450.companion.map.Sun
import com.nk450.companion.ride.AutoStart
import com.nk450.companion.ride.RideService
import com.nk450.companion.ui.BikePage
import com.nk450.companion.ui.Field
import com.nk450.companion.ui.GoogleMapPanel
import com.nk450.companion.ui.Ink
import com.nk450.companion.ui.Page
import com.nk450.companion.ui.TripsPage
import com.nk450.companion.ui.ask
import com.nk450.companion.ui.bigButton
import com.nk450.companion.ui.dp
import com.nk450.companion.ui.form
import com.nk450.companion.ui.tabBar
import com.nk450.companion.ui.toast
import com.nk450.companion.nav.Navigator
import com.nk450.companion.nav.SharedPlace
import java.io.IOException
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

/** The phone screen. It only shows state, so closing it never stops a ride. */
@SuppressLint("SetTextI18n")
class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var picture: ImageView
    private lateinit var result: TextView
    private lateinit var logs: TextView
    private lateinit var goal: TextView
    private lateinit var body: FrameLayout
    private lateinit var mark: (Int) -> Unit
    private var tab = 0
    val prefs: SharedPreferences by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private var searching = false
    private var afterPermission: (() -> Unit)? = null

    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val next = afterPermission; afterPermission = null
        next?.invoke()
    }
    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) toast(try {
            contentResolver.openOutputStream(uri, "wt")?.use { RideDb.get(this).backup(it) } ?: throw IOException("no access")
            "Backup saved"
        } catch (e: IOException) { AppLog.log("[BACKUP] $e"); "The backup could not be saved" })
    }
    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) toast(try {
            val n = contentResolver.openInputStream(uri)?.use { RideDb.restore(this, it) } ?: throw IOException("no access")
            "Restored $n trips"
        } catch (e: IOException) { AppLog.log("[BACKUP] $e"); "That file is not a backup from this app" })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RideService.headingUp = prefs.getBoolean("headingUp", true)
        RideService.colors = prefs.getInt("colors", RideService.AUTO)
        if (prefs.getBoolean("avoid", false) != RideService.avoidExpressways) RideService.avoidExpressways(prefs.getBoolean("avoid", false))
        body = FrameLayout(this)
        val (bar, marker) = tabBar(listOf("Ride", "Trips", "Bike", "Setup"), ::show)
        mark = marker
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ink.back) }
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bar)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        setContentView(root)
        ridePage = buildRide(); setupPage = buildSetup()
        show(savedInstanceState?.getInt("tab") ?: 0)
        RideService.loadGoal(this)
        showDestination()
        if (savedInstanceState == null) receive(intent)
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt("tab", tab) }

    // ---- pages ----

    private lateinit var ridePage: View
    private lateinit var setupPage: View

    private fun show(i: Int) {
        tab = i; mark(i)
        body.removeAllViews()
        body.addView(when (i) { 1 -> TripsPage(this).build(); 2 -> BikePage(this).build(); 3 -> setupPage; else -> ridePage })
    }

    /** Rebuilds a page after its data changed, if it is still the one on screen. */
    fun reload(page: Any) {
        if (isDestroyed || tab != (if (page is TripsPage) 1 else 2)) return
        val y = (body.getChildAt(0) as? Page)?.scrollY ?: 0
        show(tab)
        body.getChildAt(0).post { body.getChildAt(0)?.scrollTo(0, y) }
    }

    private fun buildRide() = Page(this).apply {
        title("NK450 Companion")
        status = label(16f, Ink.accent)
        picture = ImageView(this@MainActivity).apply { adjustViewBounds = true; setBackgroundColor(Color.DKGRAY); col.addView(this) }
        googleSlot = FrameLayout(this@MainActivity).apply { visibility = View.GONE }
        col.addView(googleSlot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)))
        screens = LinearLayout(this@MainActivity).apply {
            for ((t, f) in listOf<Pair<String, (RideService) -> Unit>>("Zoom in" to { it.zoom(1) }, "Zoom out" to { it.zoom(-1) }, "Next screen" to { it.nextScreen() }))
                addView(bigButton(t, false) { RideService.instance?.let(f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        col.addView(screens)
        connectButtons = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
        connectButtons.addView(bigButton("Connect to my dash", true) { connect() })
        connectButtons.addView(bigButton("Use on the phone only", false) { start(null) })
        col.addView(connectButtons)
        stopButton = button("Stop") { stopService(Intent(this@MainActivity, RideService::class.java)) }
        heading("Where to")
        val query = EditText(this@MainActivity).apply {
            hint = "Search a destination"; textSize = 17f; setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            setSingleLine(); imeOptions = EditorInfo.IME_ACTION_SEARCH; minHeight = dp(52); col.addView(this)
            setOnEditorActionListener { _, _, _ -> search(text.toString()); true }
        }
        button("Search") { search(query.text.toString()) }
        pair("Home", "Work", { special(RideDb.HOME, "Home") }, { special(RideDb.WORK, "Work") })
        pair("Saved places", "Gas stations", { showSaved() }, { findFuel() })
        goal = label(16f)
        traffic = button("Check traffic in Google Maps") {
            RideService.destination?.at?.let { d ->
                val link = Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${d.lat},${d.lon}")
                try { startActivity(Intent(Intent.ACTION_VIEW, link).setPackage("com.google.android.apps.maps")) }
                catch (_: ActivityNotFoundException) { open(Intent(Intent.ACTION_VIEW, link), "Google Maps is not installed") }
            }
        }
        keep = button("Save this place") { savePlace() }
        button("Clear destination") { setDestination(null) }
        label(13f, Color.LTGRAY, "Or find a place in Google Maps, tap Share and choose \"Navigate on my 450NK\".")
    }

    // ---- Google's map on the phone screen ----

    private lateinit var googleSlot: FrameLayout
    private var google: GoogleMapPanel? = null
    private val googlePossible by lazy { GoogleMapPanel.hasKey(this) }

    /** Off while the ride is meant for the dash, so Google's map is never used together with the bike's screen. */
    private fun googleWanted() = (googlePossible || prefs.getBoolean("googleTest", false)) && prefs.getBoolean("googleMap", true) &&
        RideService.instance?.wantsDash != true

    private fun showGoogle(): Boolean {
        if (!googleWanted()) { dropGoogle(); return false }
        val panel = google ?: GoogleMapPanel(this).also { google = it; googleSlot.addView(it); it.resume() }
        googleSlot.visibility = View.VISIBLE
        val service = RideService.instance
        val pose = service?.currentPose() ?: position()?.let { Pose(it, 0.0, 0.0, 0, 0f) }
        val night = service?.night() ?: (RideService.colors == RideService.NIGHT ||
            RideService.colors == RideService.AUTO && pose != null && Sun.isDark(pose.at, System.currentTimeMillis()))
        panel.show(pose, RideService.headingUp && service != null, service?.route(), RideService.destination, night)
        return true
    }
    private fun dropGoogle() {
        google?.let { it.pause(); it.destroy() }; google = null; googleSlot.visibility = View.GONE
    }
    private fun phoneMapName() = if (!googlePossible) "Phone map: our map (Google Maps needs a key)" else if (prefs.getBoolean("googleMap", true)) "Phone map: Google Maps" else "Phone map: our map"

    private lateinit var autoText: TextView
    private lateinit var mapText: TextView
    private lateinit var traffic: View
    private lateinit var keep: View
    private lateinit var screens: View
    private lateinit var connectButtons: LinearLayout
    private lateinit var stopButton: View

    private fun buildSetup() = Page(this).apply {
        title("Setup")
        heading("Dash")
        button("Scan a new dash QR") { scan() }
        heading("Connect by itself")
        autoText = label(15f, Ink.soft)
        button("Choose my bike") { chooseBike() }
        button("Allow the app to start by itself") { allowAutoStart() }
        heading("Map")
        mapText = label(15f, Ink.soft)
        button("Download the offline map") { downloadMap() }
        lateinit var provider: Button
        provider = button(phoneMapName()) {
            if (!googlePossible) toast("This build has no Google Maps key yet. The dash always uses our own map.")
            else { prefs.edit().putBoolean("googleMap", !prefs.getBoolean("googleMap", true)).apply(); provider.text = phoneMapName() }
        }
        label(13f, Ink.soft, "Google Maps shows live traffic on the phone screen while the dash is not in use. The dash always shows our own map.")
        val names = listOf("Map colors: automatic", "Map colors: always day", "Map colors: always night")
        lateinit var colors: Button
        colors = button(names[RideService.colors]) {
            RideService.colors = (RideService.colors + 1) % 3; prefs.edit().putInt("colors", RideService.colors).apply(); colors.text = names[RideService.colors]
        }
        heading("Options")
        switch("Turn the map with my direction", RideService.headingUp) { RideService.headingUp = it; prefs.edit().putBoolean("headingUp", it).apply() }
        switch("Avoid expressways and tolls", RideService.avoidExpressways) { RideService.avoidExpressways(it); prefs.edit().putBoolean("avoid", it).apply() }
        switch("Look up place names for trips", prefs.getBoolean("names", true)) { prefs.edit().putBoolean("names", it).apply() }
        label(13f, Ink.soft, "Trips stay on this phone. Place names are looked up by sending only the start and end position to the OpenStreetMap search service.")
        heading("Handlebar buttons (experimental)")
        switch("Use the handlebar buttons", prefs.getBoolean("handlebar", false)) { prefs.edit().putBoolean("handlebar", it).apply(); RideService.instance?.useHandlebar(it) }
        label(13f, Ink.soft, "Up and down zoom, enter switches between map and ride screen. The bike sends its buttons as Bluetooth volume, so while this is on you cannot change the media volume, and volume buttons on your intercom count as presses too. Test it parked first.")
        heading("Your records")
        button("Save a backup") { saveBackup.launch("nk450-backup.db") }
        button("Restore a backup") {
            if (RideService.instance != null) toast("Stop the ride first")
            else ask("Restore a backup?", "This replaces all trips, fuel and other records on this phone.", "Choose file") { openBackup.launch(arrayOf("*/*")) }
        }
        heading("Help and testing")
        button("Samsung battery setup") { battery() }
        button("Share log") { shareLog() }
        label(15f, text = "Last screen-off test").typeface = Typeface.DEFAULT_BOLD
        result = label(14f)
        logs = label(10f, Color.LTGRAY).apply { typeface = Typeface.MONOSPACE }
    }

    private fun connect() {
        val saved = prefs.getString("qr", null)
        if (saved == null) scan() else start(saved)
    }

    fun open(intent: Intent, problem: String) {
        try { startActivity(intent) } catch (_: ActivityNotFoundException) { toast(problem) }
    }

    private fun downloadMap() {
        if (RideService.instance != null && OfflineMap.ready(this)) return toast("Stop the ride before updating the map")
        AlertDialog.Builder(this).setTitle("Download the Philippines map?")
            .setMessage("About 590 MB, made from OpenStreetMap. It includes all of Luzon and gives you a cleaner map that works without signal.")
            .setPositiveButton("Wi-Fi only") { _, _ -> MapDownload.start(this, false) }
            .setNeutralButton("Use mobile data too") { _, _ -> MapDownload.start(this, true) }
            .setNegativeButton("Cancel", null).let(::only)
    }

    // ---- connecting by itself ----

    private fun showAutoStart() {
        val name = prefs.getString("bikeName", null)
        autoText.text = when {
            name == null -> "Off. Pair your phone with the bike in Bluetooth settings first, then choose it here."
            prefs.getString("qr", null) == null -> "$name is chosen. Scan the dash QR once to finish."
            AutoStart.missing(this).isEmpty() -> "On. Starts when $name connects by Bluetooth. You may still need to open MotoPlay on the dash."
            else -> "$name is chosen, but Android still needs:\n" + AutoStart.missing(this).joinToString("\n")
        }
    }

    @SuppressLint("MissingPermission")
    private fun chooseBike() {
        if (!allowed(Manifest.permission.BLUETOOTH_CONNECT)) {
            if (afterPermission != null) return
            afterPermission = { if (allowed(Manifest.permission.BLUETOOTH_CONNECT)) chooseBike() else toast("Allow Nearby devices so the app can notice your bike") }
            return permission.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
        }
        val paired = getSystemService(BluetoothManager::class.java).adapter?.bondedDevices.orEmpty().sortedByDescending { it.name.orEmpty().contains("cfmoto", true) }
        if (paired.isEmpty()) return toast("No paired devices. Pair your phone with the bike in Bluetooth settings first.")
        val names = paired.map { it.name ?: it.address } + "Turn off"
        AlertDialog.Builder(this).setTitle("Which one is your bike?").setItems(names.toTypedArray()) { _, i ->
            val d = paired.getOrNull(i)
            prefs.edit().putString("bikeBluetooth", d?.address).putString("bikeName", d?.let { names[i] }).apply()
            AppLog.log("[AUTO] ${if (d == null) "off" else "bike chosen"}")
            showAutoStart()
        }.setNegativeButton("Cancel", null).let(::only)
    }

    private fun allowAutoStart() = withPermissions {
        when {
            !allowed(Manifest.permission.ACCESS_BACKGROUND_LOCATION) -> {
                afterPermission = { showAutoStart() }
                toast("Choose \"Allow all the time\"")
                permission.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
            }
            AutoStart.missing(this).isNotEmpty() -> battery()
            else -> toast("Everything is allowed")
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receive(intent) }

    // ---- places shared from other apps ----

    private fun receive(intent: Intent?) {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = when (intent.action) {
            ACTION_CONNECT -> return connect()
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> return
        }
        val shared = text?.let(SharedPlace::parse) ?: return toast("No place found in what was shared")
        toast("Reading the shared place")
        val service = RideService.instance
        val near = service?.position()
        val open = { u: URL -> service?.open(u) ?: u.openConnection() }
        thread {
            var place = shared
            var problem: Exception? = null
            try { place = SharedPlace.follow(shared, open) } catch (e: Exception) { problem = e }
            val at = place.at
            val options = if (at != null) listOf(Place(place.name.ifEmpty { "Shared location" }, place.address, at)) else {
                val all = ArrayList<Place>()
                try { for (q in place.searches()) { all += PlaceSearch.find(q, near, open); if (all.size >= 5) break } }
                catch (e: Exception) { problem = e }
                all.distinctBy { it.at }
            }
            AppLog.log("[SHARE] exact=${at != null} matches=${options.size}" + (problem?.let { " problem=${it.javaClass.simpleName}" } ?: ""))
            runOnUiThread {
                when {
                    isDestroyed -> Unit
                    at != null -> confirm(options[0])
                    options.isNotEmpty() -> showPlaces(options, near, "Which one is \"${place.name}\"?")
                    problem != null -> toast("Could not read the shared place. Check mobile data and share it again.")
                    else -> toast("\"${place.name}\" is not on our map. In Google Maps, hold your finger on the spot to drop a pin, then share that pin.")
                }
            }
        }
    }

    private fun confirm(p: Place) {
        val saved = prefs.getString("qr", null)
        val dialog = AlertDialog.Builder(this).setTitle("Navigate to ${p.name}?")
        if (p.detail.isNotEmpty()) dialog.setMessage(p.detail)
        if (RideService.instance != null || saved == null) dialog.setPositiveButton("Navigate") { _, _ -> setDestination(p); if (RideService.instance == null) start(null) }
        else dialog.setPositiveButton("Connect to dash") { _, _ -> setDestination(p); start(saved) }
            .setNeutralButton("Phone only") { _, _ -> setDestination(p); start(null) }
        dialog.setNegativeButton("Cancel", null).let(::only)
    }

    // Not a view, because views that are off screen do not run delayed work.
    private val ticker = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            val service = RideService.instance
            status.text = RideService.status
            showDestination()
            if (tab == 3) {
                showAutoStart()
                mapText.text = OfflineMap.state(this@MainActivity)
            }
            val google = tab == 0 && showGoogle()
            picture.visibility = if (service == null || google) View.GONE else View.VISIBLE
            if (!google) service?.picture()?.let(picture::setImageBitmap)
            service?.report?.lastResult?.let { prefs.edit().putString("result", it).apply() }
            result.text = prefs.getString("result", null) ?: "None yet. Start the map, lock the phone for a minute, then unlock it."
            if (tab == 3) logs.text = AppLog.tail(40)
            ticker.postDelayed(this, 700)
        }
    }
    override fun onResume() { super.onResume(); ticker.removeCallbacks(refresh); google?.resume(); refresh.run(); if (tab == 1 || tab == 2) show(tab) }
    override fun onPause() { ticker.removeCallbacks(refresh); google?.pause(); super.onPause() }

    private fun start(qr: String?) = withPermissions {
        startForegroundService(Intent(this, RideService::class.java)
            .putExtra(RideService.EXTRA_QR, qr))
    }

    private fun search(text: String) {
        if (searching) return // Enter can arrive twice, once for press and once for release
        val q = text.trim()
        if (q.length < 3) return toast("Type at least 3 letters")
        currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        searching = true
        toast("Searching")
        val service = RideService.instance
        val near = service?.position()
        thread {
            val found = try { Result.success(PlaceSearch.find(q, near) { u -> service?.open(u) ?: u.openConnection() }) }
                catch (e: Exception) { AppLog.log("[DEST] search failed: $e"); Result.failure(e) }
            runOnUiThread { searching = false; if (!isDestroyed) showPlaces(found.getOrNull(), near) }
        }
    }

    private fun showPlaces(places: List<Place>?, near: LatLon?, title: String = "Choose a destination") {
        if (places == null) return toast("Search failed. Check mobile data and try again.")
        if (places.isEmpty()) return toast("Nothing found. Try the town name too.")
        val rows = places.map { p ->
            val far = near?.let { String.format(Locale.US, " (%.1f km)", MapMath.distance(it, p.at) / 1000) }.orEmpty()
            p.name + far + if (p.detail.isEmpty()) "" else "\n" + p.detail
        }
        AlertDialog.Builder(this).setTitle(title)
            .setItems(rows.toTypedArray()) { _, i -> confirm(places[i]) }.setNegativeButton("Cancel", null).let(::only)
    }

    private var question: AlertDialog? = null

    /** Shows one dialog at a time, so a newly shared place replaces the previous question. */
    private fun only(b: AlertDialog.Builder) { question?.dismiss(); question = b.show() }

    override fun onDestroy() { question?.dismiss(); google?.destroy(); google = null; super.onDestroy() }

    // ---- saved places and gas ----

    private fun special(kind: String, name: String) {
        val known = RideDb.get(this).places().firstOrNull { it.kind == kind }?.place
        val here = position()
        val options = buildList<Pair<String, () -> Unit>> {
            if (known != null) add("Navigate to $name" to { confirm(known) })
            RideService.destination?.let { d -> add("Set $name to \"${d.name}\"" to { store(kind, name, d.at) }) }
            if (here != null) add("Set $name to where I am now" to { store(kind, name, here) })
        }
        if (options.isEmpty()) return toast("Search for your $name first, then tap this button again to save it.")
        AlertDialog.Builder(this).setTitle(name).setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .setNegativeButton("Cancel", null).let(::only)
    }
    private fun store(kind: String, name: String, at: LatLon) { RideDb.get(this).savePlace(kind, Place(name, "", at)); toast("$name saved") }

    private fun savePlace() {
        val d = RideService.destination ?: return
        form("Save this place", listOf(Field("Name", d.name, number = false))) { v, _ ->
            if (v[0].isEmpty()) return@form "Type a name"
            RideDb.get(this).savePlace(RideDb.FAVORITE, Place(v[0], d.detail, d.at)); toast("Saved"); null
        }
    }

    private fun showSaved() {
        val all = RideDb.get(this).places().filter { it.kind == RideDb.FAVORITE || it.kind == RideDb.RECENT }.sortedBy { it.kind != RideDb.FAVORITE }
        if (all.isEmpty()) return toast("Nothing here yet. Places you navigate to appear here.")
        val rows = all.map { (if (it.kind == RideDb.FAVORITE) "\u2605 " else "") + it.place.name + if (it.place.detail.isEmpty()) "" else "\n" + it.place.detail }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Saved and recent places").setItems(rows) { _, i -> confirm(all[i].place) }
            .setNeutralButton("Remove some") { _, _ ->
                val marked = BooleanArray(all.size)
                AlertDialog.Builder(this).setTitle("Remove").setMultiChoiceItems(rows, marked) { _, i, on -> marked[i] = on }
                    .setPositiveButton("Remove") { _, _ -> all.forEachIndexed { i, p -> if (marked[i]) RideDb.get(this).deletePlace(p.id) } }
                    .setNegativeButton("Cancel", null).let(::only)
            }.setNegativeButton("Cancel", null).let(::only)
    }

    @SuppressLint("MissingPermission")
    private fun position(): LatLon? = RideService.instance?.position() ?: if (!allowed(Manifest.permission.ACCESS_FINE_LOCATION)) null else
        getSystemService(LocationManager::class.java).let { m -> m.allProviders.mapNotNull { m.getLastKnownLocation(it) }.maxByOrNull { it.time } }
            ?.let { LatLon(it.latitude, it.longitude) }

    private fun findFuel() = withPermissions {
        val here = position()
        if (here == null) toast("Your position is not known yet. Start the map first.") else {
            toast("Looking for gas stations")
            val online = {
                thread {
                    val found = try { PlaceSearch.fuel(here) { u -> RideService.instance?.open(u) ?: u.openConnection() } }
                        catch (e: Exception) { AppLog.log("[FUEL] search failed: ${e.javaClass.simpleName}"); null }
                    runOnUiThread { showFuel(found, here) }
                }
            }
            val service = RideService.instance
            if (service == null) online() else service.fuel(here) { list -> if (list.isEmpty()) online() else runOnUiThread { showFuel(list, here) } }
        }
    }

    private fun showFuel(found: List<Place>?, here: LatLon) {
        if (isDestroyed) return
        if (found == null) return toast("Search failed. Check mobile data and try again.")
        if (found.isEmpty()) return toast("No gas station found on the map near you.")
        AppLog.log("[FUEL] ${found.size} stations")
        val near = found.take(12)
        AlertDialog.Builder(this).setTitle("Gas stations, straight line distance")
            .setItems(near.map { "${it.name}  ${String.format(Locale.US, "%.1f km", MapMath.distance(here, it.at) / 1000)}" }.toTypedArray()) { _, i ->
                val stop = near[i]
                val last = RideService.afterwards ?: RideService.destination
                if (last == null || RideService.instance?.progress?.arrived == true) confirm(stop)
                else AlertDialog.Builder(this).setTitle(stop.name).setMessage("You are going to ${last.name}.")
                    .setPositiveButton("Stop here, then continue") { _, _ -> setDestination(stop, last) }
                    .setNeutralButton("Go here only") { _, _ -> setDestination(stop) }.setNegativeButton("Cancel", null).let(::only)
            }.setNegativeButton("Cancel", null).let(::only)
    }

    private fun setDestination(p: Place?, then: Place? = null) {
        if (p != null) show(0)
        RideService.navigateTo(p, then)
        RideService.saveGoal(this, p, then)
        if (p != null && then == null) RideDb.get(this).savePlace(RideDb.RECENT, p)
        AppLog.log("[DEST] ${if (p == null) "cleared" else "set"}")
        showDestination()
    }

    private fun showDestination() { 
        val p = RideService.instance?.progress
        val rest = when { p == null -> ""; p.arrived -> "\nArrived"; else -> "\n${Navigator.distance(p.metersLeft)}, ${Navigator.duration(p.secondsLeft)}" }
        traffic.visibility = if (RideService.destination == null) View.GONE else View.VISIBLE
        keep.visibility = traffic.visibility
        screens.visibility = if (RideService.instance == null) View.GONE else View.VISIBLE
        stopButton.visibility = screens.visibility
        // While the ride runs only on the phone, connecting to the dash stays one tap away.
        connectButtons.visibility = if (RideService.instance?.wantsDash == true) View.GONE else View.VISIBLE
        connectButtons.getChildAt(1).visibility = if (RideService.instance == null) View.VISIBLE else View.GONE
        goal.text = "Destination: ${RideService.destination?.name ?: "none"}$rest" + (RideService.afterwards?.let { "\nThen: ${it.name}" } ?: "")
    }

    private fun scan() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code ->
                val raw = code.rawValue.orEmpty()
                if (QrData.parse(raw) == null) {
                    AppLog.log("[QR] not a dash pairing code")
                    toast("That is not the MotoPlay pairing QR. Open MotoPlay on the dash and scan the code there.")
                } else {
                    prefs.edit().putString("qr", raw).apply()
                    start(raw)
                }
            }
            .addOnFailureListener { AppLog.log("[QR] scanner failed: ${it.message}"); toast("Scanner not ready. Check internet and try again.") }
    }

    private fun withPermissions(action: () -> Unit) {
        val wanted = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.POST_NOTIFICATIONS); add(Manifest.permission.NEARBY_WIFI_DEVICES) }
        }
        if (allowed(Manifest.permission.ACCESS_FINE_LOCATION) && (Build.VERSION.SDK_INT < 33 || allowed(Manifest.permission.NEARBY_WIFI_DEVICES))) action()
        else {
            afterPermission = {
                if (allowed(Manifest.permission.ACCESS_FINE_LOCATION)) action()
                else toast("Precise location is needed for the map and for joining the dash Wi-Fi")
            }
            permission.launch(wanted.toTypedArray())
        }
    }

    private fun battery() {
        val free = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        toast(if (free) "Battery is already Unrestricted. Also add this app to Never sleeping apps." else "Tap Battery, then choose Unrestricted")
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun shareLog() {
        val file = AppLog.logFile() ?: return
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share log"))
    }

    private fun allowed(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    companion object { const val ACTION_CONNECT = "com.nk450.companion.CONNECT" }
}
