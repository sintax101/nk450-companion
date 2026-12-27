// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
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
)

/** Draws the map onto any Canvas. No View, window or display is involved. */
class MapRenderer(private val tiles: TileStore) {
    private val camera = Camera()
    private val autoZoom = AutoZoom()
    private var tileZoom: Int? = null
    /** Current zoom, for the log. */
    @Volatile var zoom = 0.0
        private set
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val clock = SimpleDateFormat("HH:mm", Locale.US)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 122, 255); style = Paint.Style.STROKE; strokeWidth = 6f
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(215, 40, 50); style = Paint.Style.STROKE }
    private val source = Rect()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; isFakeBoldText = true }
    private val arrow = Path().apply { moveTo(0f, -24f); lineTo(17f, 20f); lineTo(0f, 11f); lineTo(-17f, 20f); close() }
    private val path = Path()
    private val box = RectF()

    fun draw(c: Canvas, w: Int, h: Int, s: MapState, nowMs: Long) {
        c.drawColor(Color.rgb(226, 224, 218))
        val pose = s.pose
        if (pose == null) {
            text.textSize = h * 0.09f; text.textAlign = Paint.Align.CENTER; text.color = Color.DKGRAY
            c.drawText("Waiting for GPS", w / 2f, h / 2f, text)
        } else {
            drawMap(c, w, h, s, pose, nowMs)
        }
        drawOverlay(c, w, h, s)
    }

    private fun drawMap(c: Canvas, w: Int, h: Int, s: MapState, pose: Pose, nowMs: Long) {
        val (at, heading) = camera.view(pose, nowMs)
        val rotation = if (s.headingUp) -heading.toFloat() else 0f
        val px = w / 2f
        val py = if (s.headingUp) h * 0.68f else h * 0.5f
        val toGo = s.destination?.let { MapMath.distance(at, it) }
        // The destination should fit between the arrow and the edge of the picture.
        val target = AutoZoom.target(pose.speedMps * 3.6, toGo, (if (s.headingUp) py else h * 0.5f) * 0.8, at.lat)
        zoom = autoZoom.next(target, nowMs)
        val z = AutoZoom.tileLevel(tileZoom, zoom).also { tileZoom = it }
        val scale = Math.pow(2.0, zoom - z).toFloat()
        val x0 = MapMath.worldX(at.lon, z)
        val y0 = MapMath.worldY(at.lat, z)

        c.save()
        c.translate(px, py); c.rotate(rotation); c.scale(scale, scale)
        val reach = hypot(maxOf(px, w - px), maxOf(py, h - py)) / scale
        val limit = 1 shl z
        for (ty in floor((y0 - reach) / MapMath.TILE).toInt()..ceil((y0 + reach) / MapMath.TILE).toInt() - 1) {
            if (ty !in 0 until limit) continue
            for (tx in floor((x0 - reach) / MapMath.TILE).toInt()..ceil((x0 + reach) / MapMath.TILE).toInt() - 1) {
                val left = (tx * MapMath.TILE - x0).toFloat()
                val top = (ty * MapMath.TILE - y0).toFloat()
                // Skip corner tiles that rotation can never bring into view.
                val nx = 0f.coerceIn(left, left + MapMath.TILE); val ny = 0f.coerceIn(top, top + MapMath.TILE)
                if (hypot(nx, ny) > reach) continue
                drawTile(c, z, Math.floorMod(tx, limit), ty, left, top)
            }
        }
        if (s.track.size > 1) {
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
            c.drawLine(0f, 0f, x, y, linePaint)
            fill.color = Color.WHITE; c.drawCircle(x, y, 15f / scale, fill)
            fill.color = Color.rgb(215, 40, 50); c.drawCircle(x, y, 11f / scale, fill)
        }
        c.restore()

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
            val part = size shr up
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
            val goal = "$far straight line"
            text.textAlign = Paint.Align.LEFT; text.textSize = 7 * u
            box.set(3 * u, h - 14 * u, text.measureText(goal) + 9 * u, h - 3 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
            c.drawText(goal, 6 * u, h - 6 * u, text)
            text.textAlign = Paint.Align.RIGHT
        }

        // Required by the OpenStreetMap licence.
        val credit = "\u00a9 OpenStreetMap contributors"
        text.textSize = 4.2f * u
        box.set(w - text.measureText(credit) - 3 * u, h - 6 * u, w.toFloat(), h.toFloat()); c.drawRect(box, fill)
        c.drawText(credit, w - 1.5f * u, h - 1.7f * u, text)
    }

}
