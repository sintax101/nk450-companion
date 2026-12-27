// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
    val simulated: Boolean,
    val gpsStale: Boolean,
)

/** Draws the map onto any Canvas. No View, window or display is involved. */
class MapRenderer(private val tiles: TileStore) {
    private val camera = Camera()
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val clock = SimpleDateFormat("HH:mm", Locale.US)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 122, 255); style = Paint.Style.STROKE; strokeWidth = 6f
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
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
        val x0 = MapMath.worldX(at.lon, ZOOM)
        val y0 = MapMath.worldY(at.lat, ZOOM)

        c.save()
        c.translate(px, py); c.rotate(rotation); c.scale(SCALE, SCALE)
        val reach = hypot(maxOf(px, w - px), maxOf(py, h - py)) / SCALE
        val limit = 1 shl ZOOM
        for (ty in floor((y0 - reach) / MapMath.TILE).toInt()..ceil((y0 + reach) / MapMath.TILE).toInt() - 1) {
            if (ty !in 0 until limit) continue
            for (tx in floor((x0 - reach) / MapMath.TILE).toInt()..ceil((x0 + reach) / MapMath.TILE).toInt() - 1) {
                val left = (tx * MapMath.TILE - x0).toFloat()
                val top = (ty * MapMath.TILE - y0).toFloat()
                // Skip corner tiles that rotation can never bring into view.
                val nx = 0f.coerceIn(left, left + MapMath.TILE); val ny = 0f.coerceIn(top, top + MapMath.TILE)
                if (hypot(nx, ny) > reach) continue
                val bmp = tiles.get(ZOOM, Math.floorMod(tx, limit), ty) ?: continue
                box.set(left, top, left + MapMath.TILE + 0.5f, top + MapMath.TILE + 0.5f)
                c.drawBitmap(bmp, null, box, tilePaint)
            }
        }
        if (s.track.size > 1) {
            path.rewind()
            s.track.forEachIndexed { i, p ->
                val x = (MapMath.worldX(p.lon, ZOOM) - x0).toFloat(); val y = (MapMath.worldY(p.lat, ZOOM) - y0).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.lineTo(0f, 0f)
            trackPaint.strokeWidth = 6f / SCALE
            c.drawPath(path, trackPaint)
        }
        c.restore()

        c.save()
        c.translate(px, py)
        if (!s.headingUp) c.rotate(heading.toFloat())
        c.scale(1.25f, 1.25f); fill.color = Color.WHITE; c.drawPath(arrow, fill)
        c.scale(0.8f, 0.8f); fill.color = if (s.gpsStale) Color.GRAY else Color.rgb(0, 122, 255); c.drawPath(arrow, fill)
        c.restore()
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

        val status = when { s.simulated -> "SIMULATED"; s.pose == null || s.gpsStale -> "NO GPS"; else -> "GPS OK" }
        val line = "$status  ${clock.format(Date())}"
        text.textSize = 7 * u; text.textAlign = Paint.Align.RIGHT
        val tw = text.measureText(line)
        box.set(w - tw - 7 * u, 3 * u, w - 3 * u, 14 * u); c.drawRoundRect(box, 3 * u, 3 * u, fill)
        c.drawText(line, w - 5 * u, 11 * u, text)

        // Required by the OpenStreetMap licence.
        val credit = "\u00a9 OpenStreetMap contributors"
        text.textSize = 4.2f * u
        box.set(w - text.measureText(credit) - 3 * u, h - 6 * u, w.toFloat(), h.toFloat()); c.drawRect(box, fill)
        c.drawText(credit, w - 1.5f * u, h - 1.7f * u, text)
    }

    private companion object { const val ZOOM = 16; const val SCALE = 1.5f }
}
