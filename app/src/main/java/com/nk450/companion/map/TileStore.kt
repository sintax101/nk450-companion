// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.LruCache
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Map tiles from the offline map when it covers the area, otherwise OpenStreetMap images with a
 * disk cache. Only tiles on screen are requested.
 * Downloads use mobile data explicitly, because the dash Wi-Fi has no internet.
 */
class TileStore(private val context: Context, private val log: (String) -> Unit) {
    private val dir = File(context.cacheDir, "tiles").apply { mkdirs() }
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val memory = object : LruCache<String, Bitmap>(64 shl 20) { override fun sizeOf(key: String, b: Bitmap) = b.allocationByteCount }
    private val names = LruCache<String, TileNames>(120)
    private val painter = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingDeque())
    @Volatile private var offline: OfflineMap? = null
    /** Dark colours. Only the offline map has a real night style, other tiles are recoloured while drawing. */
    @Volatile var night = false
    val drawn = AtomicInteger()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val retryAt = ConcurrentHashMap<String, Long>()
    private val pool = ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, LinkedBlockingDeque())
    @Volatile private var cellular: Network? = null
    val downloaded = AtomicInteger()
    val failed = AtomicInteger()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { cellular = network; retryAt.clear(); log("[TILES] mobile data ready") }
        override fun onLost(network: Network) { if (cellular == network) cellular = null; log("[TILES] mobile data lost") }
    }

    init {
        cm.requestNetwork(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback)
        reopen()
    }

    /** Starts using the offline map if there is one. */
    fun reopen() { painter.execute { if (offline == null) offline = OfflineMap.open(context) } }

    fun isOffline(z: Int, x: Int, y: Int) = offline?.covers(z, x, y) == true
    private fun key(z: Int, x: Int, y: Int) = if (isOffline(z, x, y)) "${if (night) "n" else "d"}$z-$x-$y" else "$z-$x-$y"
    /** Gas stations from the offline map, delivered on another thread. Empty without an offline map. */
    fun fuel(at: LatLon, done: (List<Place>) -> Unit) = painter.execute {
        done(try { offline?.fuel(at).orEmpty() } catch (e: RuntimeException) { log("[MAP] fuel: $e"); emptyList() })
    }
    fun names(z: Int, x: Int, y: Int): TileNames? = names.get("$z-$x-$y")

    /** The tile if it is in memory. Otherwise starts loading it and returns null. */
    fun get(z: Int, x: Int, y: Int): Bitmap? {
        val key = key(z, x, y)
        memory.get(key)?.let { return it }
        val map = offline
        if (map != null && map.covers(z, x, y)) {
            if (painter.queue.size > 40 || !pending.add(key)) return null
            val dark = night
            painter.execute {
                try {
                    if (names.get("$z-$x-$y") == null) names.put("$z-$x-$y", map.names(z, x, y))
                    map.draw(z, x, y, dark)?.let { memory.put(key, it); drawn.incrementAndGet() }
                } catch (e: RuntimeException) { log("[MAP] tile $key: $e") } finally { pending.remove(key) }
            }
            return null
        }
        if (SystemClock.elapsedRealtime() < (retryAt[key] ?: 0) || pool.queue.size > 60 || !pending.add(key)) return null
        pool.execute {
            try { load(key, z, x, y) }
            catch (e: IOException) {
                retryAt[key] = SystemClock.elapsedRealtime() + 10_000
                if (failed.incrementAndGet() % 20 == 1) log("[TILES] download failed: ${e.message}")
            } finally { pending.remove(key) }
        }
        return null
    }

    /** The tile only if it is already in memory. */
    fun peek(z: Int, x: Int, y: Int): Bitmap? = memory.get(key(z, x, y))

    /** Opens a web address over mobile data when there is some, otherwise over the default network. */
    fun open(url: URL): URLConnection = cellular?.openConnection(url) ?: url.openConnection()

    private fun load(key: String, z: Int, x: Int, y: Int) {
        val file = File(dir, "$key.png")
        val fresh = file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS
        val cached = if (file.exists()) BitmapFactory.decodeFile(file.path) else null
        if (cached != null) memory.put(key, cached)
        if (fresh && cached != null) return
        val url = URL("https://tile.openstreetmap.org/$z/$x/$y.png")
        val c = open(url) as HttpURLConnection
        try {
            c.connectTimeout = 8_000; c.readTimeout = 8_000
            c.setRequestProperty("User-Agent", USER_AGENT)
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val bytes = c.inputStream.use { it.readBytes() }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("bad image")
            file.writeBytes(bytes)
            memory.put(key, bmp)
            downloaded.incrementAndGet()
        } finally { c.disconnect() }
    }

    fun close() {
        cm.unregisterNetworkCallback(callback)
        pool.shutdownNow()
        painter.queue.clear()
        painter.execute { offline?.close(); offline = null }
        painter.shutdown()
    }

    companion object {
        const val USER_AGENT = "NK450Companion/0.6 (personal project; github.com/sintax101/nk450-companion)"
        private const val MAX_AGE_MS = 14L * 24 * 3600 * 1000
    }
}
