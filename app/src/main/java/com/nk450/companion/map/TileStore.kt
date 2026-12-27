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
 * OpenStreetMap image tiles with a memory and a disk cache. Only tiles on screen are requested.
 * Downloads use mobile data explicitly, because the dash Wi-Fi has no internet.
 */
class TileStore(context: Context, private val log: (String) -> Unit) {
    private val dir = File(context.cacheDir, "tiles").apply { mkdirs() }
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val memory = LruCache<String, Bitmap>(200)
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
    }

    /** The tile if it is in memory. Otherwise starts loading it and returns null. */
    fun get(z: Int, x: Int, y: Int): Bitmap? {
        val key = "$z-$x-$y"
        memory.get(key)?.let { return it }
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
    fun peek(z: Int, x: Int, y: Int): Bitmap? = memory.get("$z-$x-$y")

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
    }

    companion object {
        const val USER_AGENT = "NK450Companion/0.2 (personal project; github.com/sintax101/nk450-companion)"
        private const val MAX_AGE_MS = 14L * 24 * 3600 * 1000
    }
}
