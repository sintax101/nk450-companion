// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.nk450.companion.AppLog
import com.nk450.companion.data.RideDb
import com.nk450.companion.data.Trip
import com.nk450.companion.data.TripPoint
import com.nk450.companion.map.LatLon
import com.nk450.companion.map.LabelLayer
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.TileNames
import com.nk450.companion.map.View2d
import com.nk450.companion.map.TileStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.floor

/** One recorded trip: its route on the map and its numbers. */
class TripActivity : ComponentActivity() {
    private lateinit var tiles: TileStore

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        tiles = TileStore(this, AppLog::log)
        val db = RideDb.get(this)
        val trip = db.trips().firstOrNull { it.id == intent.getLongExtra("trip", 0) }
        if (trip == null) { finish(); return }
        val points = db.points(trip.id)
        val page = Page(this)
        page.setBackgroundColor(Ink.back)
        page.title(Format.km(trip.meters))
        page.label(15f, Ink.soft, "${Format.day(trip.start)}, ${Format.time(trip.start)} to ${Format.time(trip.end)}")
        if (points.size > 1) page.col.addView(TripMapView(this, tiles, points.map { it.at }), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(320)))
        if (trip.from != null) page.card("${trip.from} to ${trip.to}", "")
        page.card("${Format.length(trip.movingMs)} riding", "${Format.length(trip.end - trip.start)} in total with stops")
        page.card("Average ${Math.round(trip.averageKmh)} km/h", "Top speed ${Math.round(trip.maxMps * 3.6)} km/h, by GPS")
        if (trip.batteryStart > 0) {
            val used = trip.batteryStart - trip.batteryEnd
            val hours = (trip.end - trip.start) / 3_600_000.0
            page.card(if (trip.charged) "Phone was charging" else "Battery used: $used%",
                "From ${trip.batteryStart}% to ${trip.batteryEnd}%" + (if (!trip.charged && hours > 0.25) ", about ${Math.round(used / hours)}% per hour" else "") +
                    if (trip.dash) "\nMap was on the dash" else "\nPhone only, dash not connected")
        }
        page.button("Share as GPX") { share(trip, points) }
        page.button("Delete this trip") { ask("Delete this trip?", "This cannot be undone. Your odometer estimate stays the same.", "Delete") { db.delete(trip.id); finish() } }
        ViewCompat.setOnApplyWindowInsetsListener(page) { v, i ->
            val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()); v.setPadding(b.left, b.top, b.right, b.bottom); i
        }
        setContentView(page)
    }

    private fun share(trip: Trip, points: List<TripPoint>) {
        val file = File(File(cacheDir, "share").apply { mkdirs() }, "450nk-${SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date(trip.start))}.gpx")
        file.writeText(Gpx.write(points))
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share trip"))
    }

    override fun onDestroy() { tiles.close(); super.onDestroy() }
}

object Gpx {
    fun write(points: List<TripPoint>): String {
        val time = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return points.joinToString("", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"NK450 Companion\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><trkseg>\n", "</trkseg></trk></gpx>\n") {
            String.format(Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"><time>%s</time></trkpt>\n", it.at.lat, it.at.lon, time.format(Date(it.time)))
        }
    }
}

@SuppressLint("ViewConstructor")
class TripMapView(context: Context, private val tiles: TileStore, private val route: List<LatLon>) : View(context) {
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val labels = LabelLayer()

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(226, 224, 218))
        val size = MapMath.TILE * 2f // phone screens are sharp, so each tile is shown larger
        val s = size / MapMath.TILE
        val z = (17 downTo 3).firstOrNull { z ->
            (route.maxOf { MapMath.worldX(it.lon, z) } - route.minOf { MapMath.worldX(it.lon, z) }) * s < width * 0.85 &&
                (route.maxOf { MapMath.worldY(it.lat, z) } - route.minOf { MapMath.worldY(it.lat, z) }) * s < height * 0.85
        } ?: 3
        val x0 = (route.maxOf { MapMath.worldX(it.lon, z) } + route.minOf { MapMath.worldX(it.lon, z) }) / 2 - width / 2 / s
        val y0 = (route.maxOf { MapMath.worldY(it.lat, z) } + route.minOf { MapMath.worldY(it.lat, z) }) / 2 - height / 2 / s
        var waiting = false
        for (ty in floor(y0 / MapMath.TILE).toInt()..floor((y0 + height / s) / MapMath.TILE).toInt())
            for (tx in floor(x0 / MapMath.TILE).toInt()..floor((x0 + width / s) / MapMath.TILE).toInt()) {
                if (ty !in 0 until (1 shl z)) continue
                val l = ((tx * MapMath.TILE - x0) * s).toFloat(); val t = ((ty * MapMath.TILE - y0) * s).toFloat()
                box.set(l, t, l + size, t + size)
                val bmp = tiles.get(z, Math.floorMod(tx, 1 shl z), ty)
                if (bmp == null) waiting = true else c.drawBitmap(bmp, null, box, picture)
            }
        val names = ArrayList<TileNames>()
        for (ty in floor(y0 / MapMath.TILE).toInt()..floor((y0 + height / s) / MapMath.TILE).toInt())
            for (tx in floor(x0 / MapMath.TILE).toInt()..floor((x0 + width / s) / MapMath.TILE).toInt()) tiles.names(z, tx, ty)?.let { names += it }
        if (names.isNotEmpty()) {
            val whole = MapMath.TILE * (1 shl z).toDouble()
            labels.draw(c, View2d((x0 + width / 2 / s) / whole, (y0 + height / 2 / s) / whole, whole * s, 0f, width / 2f, height / 2f, width, height), names, z + 1.0, false, emptyList(), height * 0.55f / 100f)
        }
        val path = Path()
        route.forEachIndexed { i, p ->
            val x = ((MapMath.worldX(p.lon, z) - x0) * s).toFloat(); val y = ((MapMath.worldY(p.lat, z) - y0) * s).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        line.color = Color.rgb(12, 60, 140); line.strokeWidth = 18f; c.drawPath(path, line)
        line.color = Color.rgb(40, 130, 255); line.strokeWidth = 12f; c.drawPath(path, line)
        for ((p, color) in listOf(route.first() to Color.rgb(20, 140, 70), route.last() to Color.rgb(215, 40, 50))) {
            val x = ((MapMath.worldX(p.lon, z) - x0) * s).toFloat(); val y = ((MapMath.worldY(p.lat, z) - y0) * s).toFloat()
            fill.color = Color.WHITE; c.drawCircle(x, y, 22f, fill); fill.color = color; c.drawCircle(x, y, 16f, fill)
        }
        fill.textSize = 28f; fill.textAlign = Paint.Align.RIGHT
        val credit = "\u00a9 OpenStreetMap contributors"
        fill.color = Color.argb(200, 16, 24, 32); c.drawRect(width - fill.measureText(credit) - 16, height - 40f, width.toFloat(), height.toFloat(), fill)
        fill.color = Color.WHITE; c.drawText(credit, width - 8f, height - 11f, fill)
        if (waiting) postInvalidateDelayed(400)
    }
}
