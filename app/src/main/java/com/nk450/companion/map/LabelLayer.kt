// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Where the map is on the picture. World positions are 0..1, [size] is the world's width in pixels. */
class View2d(val x: Double, val y: Double, val size: Double, val turn: Float, val px: Float, val py: Float, val w: Int, val h: Int) {
    private val c = cos(Math.toRadians(turn.toDouble())); private val s = sin(Math.toRadians(turn.toDouble()))
    fun sx(wx: Double, wy: Double) = (px + (wx - x) * size * c - (wy - y) * size * s).toFloat()
    fun sy(wx: Double, wy: Double) = (py + (wx - x) * size * s + (wy - y) * size * c).toFloat()
}

/** Draws road and place names along the road, always readable and never on top of each other. */
class LabelLayer {
    private class Anchor(val x: Double, val y: Double, val angle: Double, val length: Double, var flipped: Boolean)
    private val anchors = HashMap<String, Anchor>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true; strokeJoin = Paint.Join.ROUND }
    private val taken = ArrayList<FloatArray>()

    fun draw(c: Canvas, v: View2d, tiles: List<TileNames>, zoom: Double, night: Boolean, avoid: List<RectF>) {
        val u = v.h / 100f
        taken.clear()
        val area = RectF(5 * u, 7 * u, v.w - 5 * u, v.h - 7 * u)
        // The rider's own arrow stays clear.
        taken += floatArrayOf(v.px, v.py, 8 * u)
        val roads = tiles.flatMap { it.roads }.groupBy { it.name }
        anchors.keys.retainAll(roads.keys)
        var shown = 0
        for ((name, parts) in roads.entries.sortedWith(compareBy({ e -> e.value.minOf { it.rank } }, { if (it.key in anchors) 0 else 1 }))) {
            if (shown >= 12) break
            val rank = parts.minOf { it.rank }
            paint.textSize = (if (rank <= 2) 7.2f else if (rank <= 4) 6.6f else 6f) * u
            val wide = paint.measureText(name)
            var a = anchors[name]
            if (a != null) {
                val x = v.sx(a.x, a.y); val y = v.sy(a.x, a.y)
                if (!area.contains(x, y) || wide > a.length * v.size * 1.2) { anchors.remove(name); a = null }
            }
            if (a == null) a = parts.mapNotNull { find(it, v, area, wide) }.maxByOrNull { it.length }?.also { anchors[name] = it } ?: continue
            var turn = MapMath.turn(0.0, Math.toDegrees(a.angle) + v.turn)
            // Turning past upright flips the text only after a clear margin, so it never flickers.
            if (a.flipped && abs(turn) < 80 || !a.flipped && abs(turn) > 100) a.flipped = !a.flipped
            if (a.flipped) turn += 180
            val x = v.sx(a.x, a.y); val y = v.sy(a.x, a.y)
            if (!claim(x, y, turn, wide, avoid)) continue
            c.save(); c.translate(x, y); c.rotate(turn.toFloat())
            text(c, name, 0f, paint.textSize * 0.36f, night, if (night) Color.rgb(232, 238, 243) else Color.rgb(35, 40, 48))
            c.restore(); shown++
        }
        val seen = HashSet<String>()
        for (p in tiles.flatMap { it.points }.sortedBy { ORDER.indexOf(it.kind).let { i -> if (i < 0) 99 else i } }) {
            val fuel = p.kind == "fuel"
            if (p.kind !in ORDER || zoom < (if (fuel) 15.3 else if (p.kind in MINOR) 15.5 else 0.0) || !seen.add("${p.kind}${p.name}${if (fuel) p.x else 0}")) continue
            val x = v.sx(p.x, p.y); val y = v.sy(p.x, p.y)
            if (!area.contains(x, y)) continue
            paint.textSize = (if (p.kind in MINOR) 6f else 7.5f) * u
            if (fuel) { if (claim(x, y, 0.0, 6 * u, avoid)) { paint.color = Color.BLACK; c.drawText("\u26FD", x, y + 2.4f * u, paint) } }
            else if (claim(x, y, 0.0, paint.measureText(p.name), avoid)) text(c, p.name, x, y + paint.textSize * 0.36f, night, if (night) Color.rgb(160, 200, 230) else Color.rgb(60, 80, 120))
        }
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, night: Boolean, color: Int) {
        paint.style = Paint.Style.STROKE; paint.strokeWidth = paint.textSize * 0.28f
        paint.color = if (night) Color.rgb(16, 22, 28) else Color.WHITE; c.drawText(s, x, y, paint)
        paint.style = Paint.Style.FILL; paint.color = color; c.drawText(s, x, y, paint)
    }

    /** Reserves the space of a text, or returns false when something is already there. */
    private fun claim(x: Float, y: Float, turn: Double, wide: Float, avoid: List<RectF>): Boolean {
        val r = paint.textSize * 0.6f
        val dx = cos(Math.toRadians(turn)).toFloat(); val dy = sin(Math.toRadians(turn)).toFloat()
        val n = maxOf(1, Math.ceil((wide / (r * 1.6f)).toDouble()).toInt())
        val mine = (0..n).map { i -> val t = (i.toFloat() / n - 0.5f) * wide; floatArrayOf(x + dx * t, y + dy * t, r) }
        for (m in mine) {
            if (taken.any { hypot(it[0] - m[0], it[1] - m[1]) < it[2] + r }) return false
            if (avoid.any { m[0] > it.left - r && m[0] < it.right + r && m[1] > it.top - r && m[1] < it.bottom + r }) return false
        }
        taken += mine
        return true
    }

    /** The longest nearly straight visible piece of a road that has room for the text. */
    private fun find(road: RoadName, v: View2d, area: RectF, wide: Float): Anchor? {
        var best: Anchor? = null
        var sx = 0f; var sy = 0f; var ex = 0f; var ey = 0f; var dir = Double.NaN
        fun close() {
            if (dir.isNaN()) return
            val len = hypot(ex - sx, ey - sy)
            if (len > wide * 1.05f && len / v.size > (best?.length ?: 0.0)) {
                // Back from the picture to the world, so the name stays with the road.
                val mx = (sx + ex) / 2 - v.px; val my = (sy + ey) / 2 - v.py
                val t = Math.toRadians(-v.turn.toDouble())
                val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
                best = Anchor(v.x + (mx * cos(t) - my * sin(t)) / v.size, v.y + (mx * sin(t) + my * cos(t)) / v.size, angle + t,
                    len / v.size, abs(Math.toDegrees(angle)) > 90)
            }
            dir = Double.NaN
        }
        val p = road.pts
        for (i in 0 until p.size / 2 - 1) {
            val line = clip(v.sx(p[2 * i], p[2 * i + 1]), v.sy(p[2 * i], p[2 * i + 1]), v.sx(p[2 * i + 2], p[2 * i + 3]), v.sy(p[2 * i + 2], p[2 * i + 3]), area)
            if (line == null) { close(); continue }
            val d = Math.toDegrees(atan2((line[3] - line[1]).toDouble(), (line[2] - line[0]).toDouble()))
            val joined = !dir.isNaN() && hypot(line[0] - ex, line[1] - ey) < 1f && abs(MapMath.turn(dir, d)) < 14
            if (!joined) { close(); sx = line[0]; sy = line[1]; dir = d }
            ex = line[2]; ey = line[3]
        }
        close()
        return best
    }

    companion object {
        private val ORDER = listOf("city", "town", "fuel", "village", "suburb", "neighbourhood")
        private val MINOR = setOf("suburb", "neighbourhood")

        /** The part of a line inside a rectangle, or null when it is completely outside. */
        fun clip(x0: Float, y0: Float, x1: Float, y1: Float, r: RectF): FloatArray? = clip(x0, y0, x1, y1, r.left, r.top, r.right, r.bottom)
        fun clip(x0: Float, y0: Float, x1: Float, y1: Float, l: Float, t: Float, r: Float, b: Float): FloatArray? {
            val dx = x1 - x0; val dy = y1 - y0
            var from = 0f; var to = 1f
            for ((p, q) in listOf(-dx to x0 - l, dx to r - x0, -dy to y0 - t, dy to b - y0)) {
                if (p == 0f) { if (q < 0) return null } else {
                    val k = q / p
                    if (p < 0) from = maxOf(from, k) else to = minOf(to, k)
                }
            }
            return if (from >= to) null else floatArrayOf(x0 + from * dx, y0 + from * dy, x0 + to * dx, y0 + to * dy)
        }
    }
}
