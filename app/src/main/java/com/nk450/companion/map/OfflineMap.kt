// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import android.content.Context
import android.graphics.Bitmap
import com.nk450.companion.AppLog
import org.mapsforge.core.model.Tile
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.datastore.Way
import org.mapsforge.map.layer.renderer.DatabaseRenderer
import org.mapsforge.map.layer.renderer.RendererJob
import org.mapsforge.map.model.DisplayModel
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.reader.header.MapFileException
import org.mapsforge.map.rendertheme.rule.RenderThemeFuture
import java.io.File

/** A road with a name. [pts] holds x, y pairs where the whole world is 0..1. Lower [rank] is more important. */
class RoadName(val name: String, val rank: Int, val pts: DoubleArray)
class PointName(val name: String, val kind: String, val x: Double, val y: Double)
class TileNames(val roads: List<RoadName>, val points: List<PointName>)

/** Draws tiles from the map file on this phone. Used from one thread only. */
class OfflineMap private constructor(context: Context, file: File) {
    private val map = MapFile(file)
    private val factory = AndroidGraphicFactory.INSTANCE ?: error("graphics")
    private val display = DisplayModel().apply { setFixedTileSize(SIZE); userScaleFactor = SIZE / 256f }
    private val renderer = DatabaseRenderer(map, factory, null, null, false, false, null)
    private val styles = HashMap<Boolean, RenderThemeFuture>()

    fun covers(z: Int, x: Int, y: Int) = z in 7..20 && map.supportsTile(Tile(x, y, z.toByte(), SIZE))

    fun draw(z: Int, x: Int, y: Int, night: Boolean): Bitmap? {
        val style = styles.getOrPut(night) { RenderThemeFuture(factory, RideStyle(night), display).also { it.run() } }
        val tile = renderer.executeJob(RendererJob(Tile(x, y, z.toByte(), SIZE), map, style, display, 1f, false, false)) ?: return null
        return AndroidGraphicFactory.getBitmap(tile)
    }

    fun names(z: Int, x: Int, y: Int): TileNames {
        val data = map.readNamedItems(Tile(x, y, z.toByte(), SIZE)) ?: return TileNames(emptyList(), emptyList())
        val roads = data.ways.mapNotNull { way ->
            val kind = way.tags.firstOrNull { it.key == "highway" }?.value ?: return@mapNotNull null
            val name = way.tags.firstOrNull { it.key == "name" }?.value ?: way.tags.firstOrNull { it.key == "ref" }?.value ?: return@mapNotNull null
            val rank = RANKS.indexOfFirst { kind.startsWith(it) }.let { if (it < 0) RANKS.size else it }
            val line = way.latLongs.firstOrNull() ?: return@mapNotNull null
            RoadName(short(name), rank, DoubleArray(line.size * 2) { i ->
                val p = line[i / 2]
                if (i % 2 == 0) MapMath.worldX(p.longitude, 0) / MapMath.TILE else MapMath.worldY(p.latitude, 0) / MapMath.TILE
            })
        }
        // Many gas stations are drawn as an area instead of a point.
        val pumps = data.ways.filter { w -> w.tags.any { it.key == "amenity" && it.value == "fuel" } }.mapNotNull { w ->
            val p = middle(w) ?: return@mapNotNull null
            PointName("", "fuel", MapMath.worldX(p.lon, 0) / MapMath.TILE, MapMath.worldY(p.lat, 0) / MapMath.TILE)
        }
        val points = pumps + data.pois.mapNotNull { poi ->
            val kind = poi.tags.firstOrNull { it.key == "place" }?.value ?: if (poi.tags.any { it.key == "amenity" && it.value == "fuel" }) "fuel" else return@mapNotNull null
            PointName(poi.tags.firstOrNull { it.key == "name" }?.value.orEmpty(), kind,
                MapMath.worldX(poi.position.longitude, 0) / MapMath.TILE, MapMath.worldY(poi.position.latitude, 0) / MapMath.TILE)
        }
        return TileNames(roads, points)
    }

    /** Gas stations in about 10 km around a position, from the map file. */
    fun fuel(at: LatLon): List<Place> {
        val z = 14
        val x = (MapMath.worldX(at.lon, z) / MapMath.TILE).toInt(); val y = (MapMath.worldY(at.lat, z) / MapMath.TILE).toInt()
        val data = map.readMapData(Tile(x - 4, y - 4, z.toByte(), SIZE), Tile(x + 4, y + 4, z.toByte(), SIZE)) ?: return emptyList()
        val areas = data.ways.filter { w -> w.tags.any { it.key == "amenity" && it.value == "fuel" } }.mapNotNull { w ->
            middle(w)?.let { Place(w.tags.firstOrNull { t -> t.key == "name" }?.value?.let(::short) ?: "Gas station", "", it) }
        }
        val all = areas + data.pois.filter { p -> p.tags.any { it.key == "amenity" && it.value == "fuel" } }.map { p ->
            Place(p.tags.firstOrNull { it.key == "name" }?.value?.let(::short) ?: "Gas station", "", LatLon(p.position.latitude, p.position.longitude))
        }
        // A station can be on the map twice, as a point and as an area.
        val out = ArrayList<Place>()
        for (p in all.sortedBy { MapMath.distance(it.at, at) }) if (out.none { MapMath.distance(it.at, p.at) < 40 }) out += p
        return out
    }

    private fun middle(w: Way): LatLon? {
        val line = w.latLongs.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return LatLon(line.sumOf { it.latitude } / line.size, line.sumOf { it.longitude } / line.size)
    }

    fun close() = map.close()

    companion object {
        const val SIZE = 512
        private val RANKS = listOf("motorway", "trunk", "primary", "secondary", "tertiary")

        /** File names can carry several languages after a separator. Only the first is shown. */
        fun short(name: String) = name.substringBefore('\r').substringBefore('\b').trim()

        fun file(c: Context) = File(c.filesDir, "philippines.map")
        fun ready(c: Context) = file(c).length() > 0

        fun open(c: Context): OfflineMap? {
            if (!ready(c)) return null
            return try {
                AndroidGraphicFactory.createInstance(c.applicationContext)
                OfflineMap(c, file(c)).also { AppLog.log("[MAP] using the offline map") }
            } catch (e: MapFileException) { AppLog.log("[MAP] offline map unreadable: ${e.message}"); null }
        }

        /** One line for the Setup page. */
        fun state(c: Context) = MapDownload.status ?: if (ready(c)) "Ready, ${file(c).length() / 1_000_000} MB. The map works without signal."
            else "Not downloaded. The map needs mobile data."
    }
}
