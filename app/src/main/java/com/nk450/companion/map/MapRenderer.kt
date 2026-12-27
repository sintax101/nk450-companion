// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import com.nk450.companion.nav.Navigator
import com.nk450.companion.nav.Progress
import com.nk450.companion.nav.Route
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/** What to draw. A plain value with no link to any screen or activity. */
data class MapState(
    val pose: Pose?,
    val track: List<LatLon>,
    val headingUp: Boolean,
    val destination: LatLon?,
    val gpsStale: Boolean,
    val route: Route? = null,
    val progress: Progress? = null,
    /** Short message such as "Finding route". */
    val note: String? = null,
    /** A warning that must stand out, such as low fuel. */
    val warning: String? = null,
    val night: Boolean = false,
    /** Added to the automatic zoom by the rider. */
    val zoomBy: Double = 0.0,
    /** Numbers for the ride screen, or null to show the map. */
    val ride: RideNumbers? = null,
)
data class RideNumbers(val tripMeters: Double, val rangeKm: Double?, val battery: Int)

/** Draws the map onto any Canvas. No View, window or display is involved. */
class MapRenderer(private val tiles: TileStore) : DashMap {
    private val camera = Camera()
    private val autoZoom = AutoZoom()
    private var tileZoom: Int? = null
    /** Current zoom, for the log. */
    @Volatile override var zoom = 0.0
        private set
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val clock = SimpleDateFormat("HH:mm", Locale.US)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 122, 255); style = Paint.Style.STROKE; strokeWidth = 6f
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(215, 40, 50); style = Paint.Style.STROKE }
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val turnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND
    }
    private val labels = LabelLayer()
    private val shownTiles = ArrayList<TileNames>()
    private val avoid = listOf(RectF(), RectF(), RectF(), RectF())
    /** Inverts brightness but keeps the colour families, for online tiles at night. */
    private val nightFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)).apply {
        postConcat(ColorMatrix(floatArrayOf(-0.574f, 1.43f, 0.144f, 0f, 0f, 0.426f, 0.43f, 0.144f, 0f, 0f, 0.426f, 1.43f, -0.856f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
        postConcat(ColorMatrix().apply { setScale(0.85f, 0.85f, 0.85f, 1f) })
    })
    private var night = false
    private val source = Rect()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; isFakeBoldText = true }
    private val arrow = Path().apply { moveTo(0f, -24f); lineTo(17f, 20f); lineTo(0f, 11f); lineTo(-17f, 20f); close() }
    private val path = Path()
    private val box = RectF()

    override fun draw(c: Canvas, w: Int, h: Int, s: MapState, nowMs: Long) {
        night = s.night; tiles.night = s.night
        c.drawColor(if (night) Color.rgb(27, 35, 44) else Color.rgb(226, 224, 218))
        val pose = s.pose
        if (s.ride != null) return drawRide(c, w, h, s, s.ride)
        if (pose == null) {
            text.textSize = h * 0.09f; text.textAlign = Paint.Align.CENTER; text.color = if (night) Color.LTGRAY else Color.DKGRAY
            c.drawText("Waiting for GPS", w / 2f, h / 2f, text)
        } else {
            drawMap(c, w, h, s, pose, nowMs)
        }
        if (s.progress != null) drawGuidance(c, w, h, s, s.progress) else drawOverlay(c, w, h, s)
        drawCredit(c, w, h)
        drawWarning(c, w, h, s)
    }

    /** Large numbers without a map. The next turn stays visible while navigating. */
    private fun drawRide(c: Canvas, w: Int, h: Int, s: MapState, r: RideNumbers) {
        val u = h / 100f
        c.drawColor(Color.rgb(12, 18, 24))
        text.color = Color.WHITE; text.textAlign = Paint.Align.CENTER
        val mid = w * 0.3f
        text.textSize = 52 * u; c.drawText(s.pose?.takeIf { !s.gpsStale }?.let { Math.round(it.speedMps * 3.6).toString() } ?: "--", mid, 52 * u, text)
        text.textSize = 7 * u; text.color = Color.rgb(150, 170, 185); c.drawText("km/h  GPS", mid, 63 * u, text)
        val rows = listOfNotNull("Trip" to String.format(Locale.US, "%.1f km", r.tripMeters / 1000), r.rangeKm?.let { "Range" to "~${it.toInt()} km" },
            "Phone" to "${r.battery}%", "Time" to clock.format(Date()))
        rows.forEachIndexed { i, (name, value) ->
            val y = (15 + i * 15) * u
            text.textAlign = Paint.Align.LEFT; text.textSize = 7 * u; text.color = Color.rgb(150, 170, 185); c.drawText(name, w * 0.6f, y, text)
            text.textAlign = Paint.Align.RIGHT; text.textSize = 11 * u; text.color = Color.WHITE; c.drawText(value, w - 6 * u, y, text)
        }
        val go = s.progress
        if (go != null) {
            fill.color = if (go.toTurn < 120 && !go.arrived) Color.rgb(0, 90, 200) else Color.rgb(28, 39, 50)
            box.set(3 * u, 72 * u, w - 3 * u, 97 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
            drawTurn(c, 17 * u, 84.5f * u, 9 * u, go)
            text.color = Color.WHITE; text.textAlign = Paint.Align.LEFT
            val main = if (go.arrived) "Arrived" else Navigator.distance(go.toTurn)
            text.textSize = 14 * u; c.drawText(main, 32 * u, 89.5f * u, text)
            val x = 32 * u + text.measureText(main) + 6 * u
            text.textSize = 8 * u; c.drawText(shorten(if (go.arrived) "" else go.next.street.ifEmpty { Navigator.words(go.next) }, w - x - 6 * u), x, 88 * u, text)
        } else s.note?.let { text.color = Color.WHITE; text.textAlign = Paint.Align.LEFT; text.textSize = 8 * u; c.drawText(it, 6 * u, 88 * u, text) }
        drawWarning(c, w, h, s)
    }

    private fun drawWarning(c: Canvas, w: Int, h: Int, s: MapState) {
        s.warning?.let { warn ->
            val u = h / 100f
            text.color = Color.WHITE; text.textAlign = Paint.Align.RIGHT; text.textSize = 7 * u
            fill.color = Color.rgb(200, 70, 0)
            box.set(w - text.measureText(warn) - 7 * u, 16 * u, w - 3 * u, 27 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
            c.drawText(warn, w - 5 * u, 24 * u, text)
        }
    }

    private fun drawMap(c: Canvas, w: Int, h: Int, s: MapState, pose: Pose, nowMs: Long) {
        val go = s.progress
        // On the route the arrow follows the road instead of small GPS errors.
        val shown = if (go != null && go.offMeters < 25 && !go.arrived)
            pose.copy(at = go.onRoute, bearing = go.bearing) else pose
        val (at, heading) = camera.view(shown, nowMs)
        val rotation = if (s.headingUp) -heading.toFloat() else 0f
        // With the turn panel at the top left, the arrow sits further right so the road ahead stays visible.
        val px = if (go != null && w > h) w * 0.64f else w / 2f
        val py = if (s.headingUp) h * 0.68f else h * 0.5f
        val toGo = s.destination?.let { MapMath.distance(at, it) }
        // The destination should fit between the arrow and the edge of the picture.
        val ahead = (if (go != null) h * 0.4f else if (s.headingUp) py else h * 0.5f) * 0.8
        val target = if (go != null) AutoZoom.onRoute(pose.speedMps * 3.6, go.toTurn, go.metersLeft, ahead, at.lat)
            else AutoZoom.target(pose.speedMps * 3.6, toGo, ahead, at.lat)
        zoom = autoZoom.next((target + s.zoomBy).coerceIn(12.5, 19.0), nowMs)
        val z = AutoZoom.tileLevel(tileZoom, zoom).also { tileZoom = it }
        val scale = Math.pow(2.0, zoom - z).toFloat()
        val x0 = MapMath.worldX(at.lon, z)
        val y0 = MapMath.worldY(at.lat, z)

        c.save()
        c.translate(px, py); c.rotate(rotation); c.scale(scale, scale)
        val reach = hypot(maxOf(px, w - px), maxOf(py, h - py)) / scale
        val limit = 1 shl z
        shownTiles.clear()
        for (ty in floor((y0 - reach) / MapMath.TILE).toInt()..ceil((y0 + reach) / MapMath.TILE).toInt() - 1) {
            if (ty !in 0 until limit) continue
            for (tx in floor((x0 - reach) / MapMath.TILE).toInt()..ceil((x0 + reach) / MapMath.TILE).toInt() - 1) {
                val left = (tx * MapMath.TILE - x0).toFloat()
                val top = (ty * MapMath.TILE - y0).toFloat()
                // Skip corner tiles that rotation can never bring into view.
                val nx = 0f.coerceIn(left, left + MapMath.TILE); val ny = 0f.coerceIn(top, top + MapMath.TILE)
                if (hypot(nx, ny) > reach) continue
                val x = Math.floorMod(tx, limit)
                tilePaint.colorFilter = if (night && !tiles.isOffline(z, x, ty)) nightFilter else null
                drawTile(c, z, x, ty, left, top)
                if (tiles.isOffline(z, x, ty)) tiles.names(z, x, ty)?.let { shownTiles += it }
            }
        }
        if (s.route != null && go != null) {
            // Only the next few kilometres can be on screen.
            path.rewind()
            path.moveTo((MapMath.worldX(go.onRoute.lon, z) - x0).toFloat(), (MapMath.worldY(go.onRoute.lat, z) - y0).toFloat())
            val end = s.route.along[go.segment] + 8_000
            for (i in go.segment + 1 until s.route.points.size) {
                val p = s.route.points[i]
                path.lineTo((MapMath.worldX(p.lon, z) - x0).toFloat(), (MapMath.worldY(p.lat, z) - y0).toFloat())
                if (s.route.along[i] > end) break
            }
            routePaint.color = Color.rgb(12, 60, 140); routePaint.strokeWidth = 16f / scale; c.drawPath(path, routePaint)
            routePaint.color = Color.rgb(40, 130, 255); routePaint.strokeWidth = 11f / scale; c.drawPath(path, routePaint)
            if (!go.arrived) {
                val t = s.route.points[go.next.begin]
                val x = (MapMath.worldX(t.lon, z) - x0).toFloat(); val y = (MapMath.worldY(t.lat, z) - y0).toFloat()
                fill.color = Color.rgb(12, 60, 140); c.drawCircle(x, y, 11f / scale, fill)
                fill.color = Color.WHITE; c.drawCircle(x, y, 7f / scale, fill)
            }
        } else if (s.track.size > 1) {
            path.rewind()
            s.track.forEachIndexed { i, p ->
                val x = (MapMath.worldX(p.lon, z) - x0).toFloat(); val y = (MapMath.worldY(p.lat, z) - y0).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.lineTo(0f, 0f)
            trackPaint.strokeWidth = 6f / scale
            c.drawPath(path, trackPaint)
        }
        s.destination?.let { d ->
            val x = (MapMath.worldX(d.lon, z) - x0).toFloat(); val y = (MapMath.worldY(d.lat, z) - y0).toFloat()
            linePaint.strokeWidth = 4f / scale
            linePaint.pathEffect = DashPathEffect(floatArrayOf(14f / scale, 10f / scale), 0f)
            if (go == null) c.drawLine(0f, 0f, x, y, linePaint)
            fill.color = Color.WHITE; c.drawCircle(x, y, 15f / scale, fill)
            fill.color = Color.rgb(215, 40, 50); c.drawCircle(x, y, 11f / scale, fill)
        }
        c.restore()

        if (shownTiles.isNotEmpty()) {
            val u = h / 100f
            if (go != null) { avoid[0].set(0f, 0f, 6 * u + minOf(104 * u, w * 0.62f), 42 * u); avoid[1].set(0f, h - 34 * u, 125 * u, h.toFloat()) }
            else { avoid[0].set(0f, 0f, 48 * u, 38 * u); avoid[1].set(0f, h - 16 * u, if (s.destination != null) 80 * u else 0f, h.toFloat()) }
            avoid[2].set(w - 55 * u, 0f, w.toFloat(), if (s.warning != null) 28 * u else 16 * u); avoid[3].set(w - 62 * u, h - 7 * u, w.toFloat(), h.toFloat())
            val world = MapMath.TILE * Math.pow(2.0, zoom)
            val whole = MapMath.TILE * (1 shl z).toDouble()
            labels.draw(c, View2d(x0 / whole, y0 / whole, world, rotation, px, py, w, h), shownTiles, zoom, night, avoid)
        }

        c.save()
        c.translate(px, py)
        if (!s.headingUp) c.rotate(heading.toFloat())
        c.scale(1.25f, 1.25f); fill.color = Color.WHITE; c.drawPath(arrow, fill)
        c.scale(0.8f, 0.8f); fill.color = if (s.gpsStale) Color.GRAY else Color.rgb(0, 122, 255); c.drawPath(arrow, fill)
        c.restore()
    }

    /** While a tile loads, a coarser or finer one already in memory stands in, so zooming never leaves holes. */
    private fun drawTile(c: Canvas, z: Int, x: Int, y: Int, left: Float, top: Float) {
        val size = MapMath.TILE
        box.set(left, top, left + size + 0.5f, top + size + 0.5f)
        tiles.get(z, x, y)?.let { c.drawBitmap(it, null, box, tilePaint); return }
        for (up in 1..4) {
            if (z - up < 0) break
            val bmp = tiles.peek(z - up, x shr up, y shr up) ?: continue
            val part = bmp.width shr up
            val sx = (x and ((1 shl up) - 1)) * part; val sy = (y and ((1 shl up) - 1)) * part
            source.set(sx, sy, sx + part, sy + part)
            c.drawBitmap(bmp, source, box, tilePaint)
            return
        }
        val half = size / 2f
        for (i in 0..3) tiles.peek(z + 1, x * 2 + (i and 1), y * 2 + (i shr 1))?.let {
            val l = left + (i and 1) * half; val t = top + (i shr 1) * half
            box.set(l, t, l + half + 0.5f, t + half + 0.5f)
            c.drawBitmap(it, null, box, tilePaint)
        }
    }

    private fun drawOverlay(c: Canvas, w: Int, h: Int, s: MapState) {
        val u = h / 100f
        fill.color = Color.argb(215, 16, 24, 32)
        box.set(3 * u, 3 * u, 45 * u, 35 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
        text.color = Color.WHITE; text.textAlign = Paint.Align.LEFT; text.textSize = 21 * u
        val speed = s.pose?.takeIf { !s.gpsStale }?.let { Math.round(it.speedMps * 3.6).toString() } ?: "--"
        c.drawText(speed, 6 * u, 23 * u, text)
        text.textSize = 6 * u
        c.drawText("km/h  GPS", 6 * u, 31.5f * u, text)

        val status = when { s.pose == null || s.gpsStale -> "NO GPS"; else -> "GPS OK" }
        val line = "$status  ${clock.format(Date())}"
        text.textSize = 7 * u; text.textAlign = Paint.Align.RIGHT
        val tw = text.measureText(line)
        box.set(w - tw - 7 * u, 3 * u, w - 3 * u, 14 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
        c.drawText(line, w - 5 * u, 11 * u, text)

        val pose = s.pose
        if (pose != null && s.destination != null) {
            val m = MapMath.distance(pose.at, s.destination)
            val far = if (m < 1_000) "${(m / 10).toInt() * 10} m" else String.format(Locale.US, "%.1f km", m / 1000)
            val goal = s.note ?: "$far straight line"
            text.textAlign = Paint.Align.LEFT; text.textSize = 7 * u
            box.set(3 * u, h - 14 * u, text.measureText(goal) + 9 * u, h - 3 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
            c.drawText(goal, 6 * u, h - 6 * u, text)
            text.textAlign = Paint.Align.RIGHT
        }

    }

    /** Turn panel at the top left, speed at the bottom left, time and distance left beside it. */
    private fun drawGuidance(c: Canvas, w: Int, h: Int, s: MapState, go: Progress) {
        val u = h / 100f
        val dark = Color.argb(225, 16, 24, 32)
        val panelW = minOf(104 * u, w * 0.62f)
        fill.color = if (go.arrived) Color.rgb(20, 120, 60) else if (go.toTurn < 120) Color.rgb(0, 90, 200) else dark
        box.set(3 * u, 3 * u, 3 * u + panelW, 39 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
        drawTurn(c, 21 * u, 21 * u, 13 * u, go)
        text.color = Color.WHITE; text.textAlign = Paint.Align.LEFT
        val x = 39 * u; val room = panelW - 39 * u
        val main = if (go.arrived) "Arrived" else Navigator.distance(go.toTurn)
        text.textSize = fit(main, 19 * u, room); c.drawText(main, x, 22 * u, text)
        val street = when {
            go.arrived -> "Destination"
            go.next.street.isEmpty() -> Navigator.words(go.next)
            // The arrow already shows the direction, so the space goes to the street name.
            go.next.type == 26 -> "${Navigator.words(go.next)}, ${go.next.street}"
            else -> go.next.street
        }
        text.textSize = 7.5f * u
        c.drawText(shorten(street, room), x, 34 * u, text)

        fill.color = dark
        box.set(3 * u, h - 31 * u, 37 * u, h - 3 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
        val speed = s.pose?.takeIf { !s.gpsStale }?.let { Math.round(it.speedMps * 3.6).toString() } ?: "--"
        text.textSize = 18 * u; c.drawText(speed, 6 * u, h - 14 * u, text)
        text.textSize = 5.5f * u; c.drawText(if (s.gpsStale) "NO GPS" else "km/h  GPS", 6 * u, h - 6 * u, text)

        val eta = clock.format(Date(System.currentTimeMillis() + (go.secondsLeft * 1000).toLong()))
        val left = s.note ?: "${Navigator.duration(go.secondsLeft)}  ${Navigator.distance(go.metersLeft)}  at $eta"
        if (!go.arrived) {
            text.textSize = 7.5f * u
            box.set(40 * u, h - 20 * u, 46 * u + text.measureText(left), h - 8.5f * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
            c.drawText(left, 43 * u, h - 11.7f * u, text)
        }
        val now = clock.format(Date())
        text.textSize = 7 * u; text.textAlign = Paint.Align.RIGHT
        box.set(w - text.measureText(now) - 7 * u, 3 * u, w - 3 * u, 14 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
        c.drawText(now, w - 5 * u, 11 * u, text)
    }

    private fun fit(s: String, size: Float, room: Float): Float {
        text.textSize = size
        val wide = text.measureText(s)
        return if (wide > room) size * room / wide else size
    }

    private fun shorten(s: String, room: Float): String {
        if (text.measureText(s) <= room) return s
        val n = text.breakText(s, true, room - text.measureText("..."), null)
        return s.take(n).trimEnd() + "..."
    }

    private fun drawTurn(c: Canvas, cx: Float, cy: Float, r: Float, go: Progress) {
        val m = go.next
        turnPaint.strokeWidth = r * 0.34f
        fill.color = Color.WHITE
        c.save(); c.translate(cx, cy)
        when {
            go.arrived || m.type in 4..6 -> {
                c.drawCircle(0f, -r * 0.25f, r * 0.62f, fill)
                path.rewind(); path.moveTo(-r * 0.5f, 0.1f * r); path.lineTo(r * 0.5f, 0.1f * r); path.lineTo(0f, r); path.close(); c.drawPath(path, fill)
                fill.color = Color.rgb(215, 40, 50); c.drawCircle(0f, -r * 0.25f, r * 0.26f, fill)
            }
            m.type == 26 -> {
                c.drawCircle(0f, 0f, r * 0.7f, turnPaint)
                text.textAlign = Paint.Align.CENTER; text.textSize = r * 0.8f; text.color = Color.WHITE
                if (m.exit > 0) c.drawText(m.exit.toString(), 0f, r * 0.29f, text)
            }
            else -> {
                val angle = Navigator.angle(m.type)
                val side = if (angle < 0) -1f else 1f
                path.rewind()
                if (kotlin.math.abs(angle) == 180) {
                    path.moveTo(-side * r * 0.45f, r); path.lineTo(-side * r * 0.45f, -r * 0.2f)
                    box.set(-r * 0.45f, -r * 0.65f, r * 0.45f, r * 0.25f)
                    path.arcTo(box, if (side > 0) 180f else 0f, side * 180f)
                    path.lineTo(side * r * 0.45f, r * 0.25f)
                    c.drawPath(path, turnPaint); head(c, side * r * 0.45f, r * 0.3f, 180f, r)
                } else {
                    val a = Math.toRadians(angle.toDouble())
                    val bx = if (angle == 0) 0f else -side * r * 0.35f
                    val by = if (angle == 0) 0f else -r * 0.1f
                    val len = r * 0.72f
                    val ex = bx + (Math.sin(a) * len).toFloat(); val ey = by - (Math.cos(a) * len).toFloat()
                    path.moveTo(bx, r); path.lineTo(bx, by); path.lineTo(ex, ey)
                    c.drawPath(path, turnPaint); head(c, ex, ey, angle.toFloat(), r)
                }
            }
        }
        c.restore()
        box.setEmpty()
    }

    private fun head(c: Canvas, x: Float, y: Float, angle: Float, r: Float) {
        c.save(); c.translate(x, y); c.rotate(angle)
        path.rewind(); path.moveTo(0f, -r * 0.55f); path.lineTo(r * 0.5f, r * 0.12f); path.lineTo(-r * 0.5f, r * 0.12f); path.close()
        fill.color = Color.WHITE; c.drawPath(path, fill)
        c.restore()
    }

    /** Required by the OpenStreetMap licence. */
    private fun drawCredit(c: Canvas, w: Int, h: Int) {
        val u = h / 100f
        fill.color = Color.argb(215, 16, 24, 32); text.color = Color.WHITE; text.textAlign = Paint.Align.RIGHT
        val credit = "\u00a9 OpenStreetMap contributors"
        text.textSize = 4.2f * u
        box.set(w - text.measureText(credit) - 3 * u, h - 6 * u, w.toFloat(), h.toFloat()); c.drawRect(box, fill)
        c.drawText(credit, w - 1.5f * u, h - 1.7f * u, text)
    }

}
