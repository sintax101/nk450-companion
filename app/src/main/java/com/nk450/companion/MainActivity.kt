// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.nk450.companion.dash.QrData
import com.nk450.companion.map.LatLon
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.Place
import com.nk450.companion.map.PlaceSearch
import com.nk450.companion.ride.RideService
import com.nk450.companion.nav.Navigator
import com.nk450.companion.nav.SharedPlace
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

/** The phone screen. It only shows state, so closing it never stops a ride. */
@SuppressLint("SetTextI18n", "UseSwitchCompatOrMaterialCode")
class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var picture: ImageView
    private lateinit var result: TextView
    private lateinit var logs: TextView
    private lateinit var goal: TextView
    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private var searching = false
    private var afterPermission: (() -> Unit)? = null

    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (allowed(Manifest.permission.ACCESS_FINE_LOCATION)) afterPermission?.invoke()
        else toast("Precise location is needed for the map and for joining the dash Wi-Fi")
        afterPermission = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(16)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        fun label(size: Float, color: Int = Color.WHITE) = TextView(this).apply {
            textSize = size; setTextColor(color); setPadding(0, dp(6), 0, dp(6)); col.addView(this)
        }
        fun heading(t: String) = label(13f, Color.rgb(140, 160, 175)).apply { text = t.uppercase(); setPadding(0, dp(18), 0, dp(4)) }
        fun button(text: String, main: Boolean = false, action: () -> Unit) = Button(this).apply {
            this.text = text; isAllCaps = false; textSize = 17f; minHeight = dp(56); setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(if (main) Color.rgb(0, 100, 215) else Color.rgb(45, 58, 70))
            setOnClickListener { action() }; col.addView(this)
        }
        fun switch(text: String, on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
            this.text = text; textSize = 16f; setTextColor(Color.WHITE); minHeight = dp(52); isChecked = on
            setOnCheckedChangeListener { _, v -> change(v) }; col.addView(this)
        }

        label(24f).apply { text = "NK450 Companion"; typeface = Typeface.DEFAULT_BOLD }
        status = label(16f, Color.rgb(37, 199, 217))
        picture = ImageView(this).apply { adjustViewBounds = true; setBackgroundColor(Color.DKGRAY); col.addView(this) }

        heading("Where to")
        val query = EditText(this).apply {
            hint = "Search a destination"; textSize = 17f; setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            setSingleLine(); imeOptions = EditorInfo.IME_ACTION_SEARCH; minHeight = dp(52); col.addView(this)
            setOnEditorActionListener { _, _, _ -> search(text.toString()); true }
        }
        button("Search") { search(query.text.toString()) }
        goal = label(16f)
        button("Clear destination") { setDestination(null) }
        label(13f, Color.LTGRAY).text = "Or find a place in Google Maps, tap Share and choose \"Navigate on my 450NK\"."

        heading("Dash")
        button("Connect to my dash", main = true) {
            val saved = prefs.getString("qr", null)
            if (saved == null) scan() else start(saved)
        }
        button("Scan a new dash QR") { scan() }
        button("Use on the phone only") { start(null) }
        button("Stop") { stopService(Intent(this, RideService::class.java)) }

        heading("Options")
        RideService.headingUp = prefs.getBoolean("headingUp", true)
        switch("Turn the map with my direction", RideService.headingUp) { RideService.headingUp = it; prefs.edit().putBoolean("headingUp", it).apply() }
        RideService.avoidExpressways(prefs.getBoolean("avoid", false))
        switch("Avoid expressways and tolls", RideService.avoidExpressways) { RideService.avoidExpressways(it); prefs.edit().putBoolean("avoid", it).apply() }

        heading("Help and testing")
        button("Samsung battery setup") { battery() }
        button("Share log") { shareLog() }
        label(15f).apply { text = "Last screen-off test"; typeface = Typeface.DEFAULT_BOLD }
        result = label(14f)
        logs = label(10f, Color.LTGRAY).apply { typeface = Typeface.MONOSPACE }

        val scroll = ScrollView(this).apply { setBackgroundColor(Color.rgb(16, 24, 32)); addView(col) }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        setContentView(scroll)
        prefs.getString("goal", null)?.split("|", limit = 3)?.let { (lat, lon, name) ->
            if (RideService.destination == null) RideService.navigateTo(Place(name, "", LatLon(lat.toDouble(), lon.toDouble())))
        }
        showDestination()
        if (savedInstanceState == null) receive(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receive(intent) }

    // ---- places shared from other apps ----

    private fun receive(intent: Intent?) {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = when (intent.action) {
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

    private val refresh = object : Runnable {
        override fun run() {
            val service = RideService.instance
            status.text = RideService.status
            showDestination()
            picture.visibility = if (service == null) View.GONE else View.VISIBLE
            service?.picture()?.let(picture::setImageBitmap)
            service?.report?.lastResult?.let { prefs.edit().putString("result", it).apply() }
            result.text = prefs.getString("result", null) ?: "None yet. Start the map, lock the phone for a minute, then unlock it."
            logs.text = AppLog.tail(40)
            picture.postDelayed(this, 700)
        }
    }
    override fun onResume() { super.onResume(); refresh.run() }
    override fun onPause() { picture.removeCallbacks(refresh); super.onPause() }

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

    override fun onDestroy() { question?.dismiss(); super.onDestroy() }

    private fun setDestination(p: Place?) {
        RideService.navigateTo(p)
        prefs.edit().putString("goal", p?.let { "${it.at.lat}|${it.at.lon}|${it.name}" }).apply()
        AppLog.log("[DEST] ${if (p == null) "cleared" else "set"}")
        showDestination()
    }

    private fun showDestination() { 
        val p = RideService.instance?.progress
        val rest = when { p == null -> ""; p.arrived -> "\nArrived"; else -> "\n${Navigator.distance(p.metersLeft)}, ${Navigator.duration(p.secondsLeft)}" }
        goal.text = "Destination: ${RideService.destination?.name ?: "none"}$rest"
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
        else { afterPermission = action; permission.launch(wanted.toTypedArray()) }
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
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
