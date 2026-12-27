// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import android.app.DownloadManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.nk450.companion.AppLog
import org.mapsforge.core.model.Tile
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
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
        val points = data.pois.mapNotNull { poi ->
            val kind = poi.tags.firstOrNull { it.key == "place" }?.value ?: if (poi.tags.any { it.key == "amenity" && it.value == "fuel" }) "fuel" else return@mapNotNull null
            PointName(poi.tags.firstOrNull { it.key == "name" }?.value.orEmpty(), kind,
                MapMath.worldX(poi.position.longitude, 0) / MapMath.TILE, MapMath.worldY(poi.position.latitude, 0) / MapMath.TILE)
        }
        return TileNames(roads, points)
    }

    fun close() = map.close()

    companion object {
        const val SIZE = 512
        private const val ADDRESS = "https://download.mapsforge.org/maps/v5/asia/philippines.map"
        private val RANKS = listOf("motorway", "trunk", "primary", "secondary", "tertiary")

        /** File names can carry several languages after a separator. Only the first is shown. */
        fun short(name: String) = name.substringBefore('\r').substringBefore('\b').trim()

        fun file(c: Context) = File(c.getExternalFilesDir(null), "philippines.map")
        private fun fresh(c: Context) = File(c.getExternalFilesDir(null), "philippines.download")
        fun ready(c: Context) = file(c).length() > 0

        fun open(c: Context): OfflineMap? {
            finish(c)
            if (!ready(c)) return null
            return try {
                AndroidGraphicFactory.createInstance(c.applicationContext)
                OfflineMap(c, file(c)).also { AppLog.log("[MAP] using the offline map") }
            } catch (e: MapFileException) { AppLog.log("[MAP] offline map unreadable: ${e.message}"); null }
        }

        /** Android's own download service continues after interruptions and while the app is closed. */
        fun download(c: Context, mobileData: Boolean) {
            val dm = c.getSystemService(DownloadManager::class.java)
            val prefs = c.getSharedPreferences("app", Context.MODE_PRIVATE)
            cancel(c)
            fresh(c).delete()
            val id = dm.enqueue(DownloadManager.Request(Uri.parse(ADDRESS)).setTitle("Philippines map for NK450 Companion")
                .setDestinationInExternalFilesDir(c, null, "philippines.download").setAllowedOverMetered(mobileData).setAllowedOverRoaming(false))
            prefs.edit().putLong("mapDownload", id).apply()
            AppLog.log("[MAP] download started")
        }

        fun cancel(c: Context) {
            val prefs = c.getSharedPreferences("app", Context.MODE_PRIVATE)
            prefs.getLong("mapDownload", -1).takeIf { it >= 0 }?.let { c.getSystemService(DownloadManager::class.java).remove(it) }
            prefs.edit().remove("mapDownload").apply()
        }

        /** Puts a completed download into use. Returns what to show to the rider. */
        fun finish(c: Context): String {
            val prefs = c.getSharedPreferences("app", Context.MODE_PRIVATE)
            val id = prefs.getLong("mapDownload", -1)
            val now = if (ready(c)) "Ready, ${file(c).length() / 1_000_000} MB. The map works without signal." else "Not downloaded. The map needs mobile data."
            if (id < 0) return now
            c.getSystemService(DownloadManager::class.java).query(DownloadManager.Query().setFilterById(id)).use { q ->
                if (q == null || !q.moveToFirst()) { prefs.edit().remove("mapDownload").apply(); return now }
                fun long(name: String) = q.getLong(q.getColumnIndexOrThrow(name))
                when (long(DownloadManager.COLUMN_STATUS).toInt()) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        val good = try { MapFile(fresh(c)).close(); true } catch (e: MapFileException) { AppLog.log("[MAP] bad download: ${e.message}"); false }
                        // Keep the file before telling Android to forget the download, which would delete it.
                        if (good) { file(c).delete(); fresh(c).renameTo(file(c)); AppLog.log("[MAP] offline map ready, ${file(c).length()} bytes") }
                        prefs.edit().remove("mapDownload").apply()
                        return if (good) "Ready. The map works without signal." else "The download was damaged. Please try again."
                    }
                    DownloadManager.STATUS_FAILED -> {
                        AppLog.log("[MAP] download failed: ${long(DownloadManager.COLUMN_REASON)}")
                        cancel(c); return "The download failed. Check free space and internet, then try again."
                    }
                    DownloadManager.STATUS_PAUSED -> return "Download waiting for a connection. It continues by itself."
                    else -> {
                        val all = long(DownloadManager.COLUMN_TOTAL_SIZE_BYTES); val done = long(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                        return if (all > 0) "Downloading: ${done * 100 / all}% of ${all / 1_000_000} MB" else "Download starting"
                    }
                }
            }
        }
    }
}
