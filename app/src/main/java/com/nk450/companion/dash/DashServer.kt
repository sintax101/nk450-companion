// SPDX-License-Identifier: AGPL-3.0-or-later
// Derived from OpenCfMoto (EasyConnProber, EasyConnDiscovery).
// Copyright (C) 2026 Alexandru and the OpenCfMoto contributors.
package com.nk450.companion.dash

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Where the video frames come from. */
interface FrameSource {
    /** The dash told us its picture size. */
    fun onCanvas(width: Int, height: Int)
    /** The dash is about to read. The next frame must be a keyframe. */
    fun onReaderAttached()
    /** Next encoded frame, or null if none arrives in time. */
    fun nextFrame(timeoutMs: Long): ByteArray?
    fun onFrameSent()
}

/**
 * Phone side of the MotoPlay link. We listen on three ports, send a probe to the dash, and the dash
 * connects back: 10922 control, 10921 video control, 10920 video data.
 */
class DashServer(
    private val context: Context,
    private val source: FrameSource,
    private val log: (String) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    @Volatile private var running = false
    private val servers = Collections.synchronizedList(ArrayList<ServerSocket>())
    private val clients = Collections.synchronizedList(ArrayList<Socket>())
    private var multicast: WifiManager.MulticastLock? = null
    private var worker: Thread? = null

    fun start(network: Network?, bindIp: Inet4Address?, gateway: Inet4Address?) {
        stop()
        val myIp = bindIp ?: network?.let { ownAddress(it) }
        val bikeIp = gateway ?: network?.let { gatewayOf(it) }
        if (myIp == null || bikeIp == null) {
            log("[LINK] no usable address on the dash network (own=$myIp dash=$bikeIp)")
            onStatus("Joined the dash Wi-Fi but got no address")
            return
        }
        running = true
        log("[LINK] phone ${myIp.hostAddress}, dash ${bikeIp.hostAddress}")
        try {
            for (port in PORTS) servers += ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(myIp, port), 10)
            }
        } catch (e: IOException) {
            log("[LINK] port in use: ${e.message}")
            onStatus("Another dash app is using the link. Force stop NConnect, OpenCfMoto and CFMOTO RIDE, then retry.")
            stop()
            return
        }
        servers.toList().forEach { s -> thread(name = "accept-${s.localPort}", isDaemon = true) { acceptLoop(s) } }
        multicast = context.applicationContext.getSystemService(WifiManager::class.java)
            .createMulticastLock("nk450").apply { setReferenceCounted(false); acquire() }
        worker = thread(name = "dash-probe", isDaemon = true) { probeLoop(network, myIp, bikeIp) }
    }

    fun stop() {
        running = false
        worker?.interrupt(); worker = null
        synchronized(servers) { servers.forEach(::closeQuietly); servers.clear() }
        dropClients()
        multicast?.let { if (it.isHeld) it.release() }
        multicast = null
    }

    /** Closing the sockets makes the probe loop invite the dash again. */
    fun dropClients() = synchronized(clients) { clients.forEach(::closeQuietly); clients.clear() }

    // ---- finding the dash ----

    private fun probeLoop(network: Network?, myIp: Inet4Address, bikeIp: Inet4Address) {
        var round = 0
        try {
            while (running) {
                if (clients.isNotEmpty()) { round = 0; Thread.sleep(1_000); continue }
                round++
                onStatus(if (round == 1) "Looking for the dash" else "Reconnecting to the dash ($round)")
                val accepted = probe(network, myIp, bikeIp, PROBE_PORT) ||
                    discover()?.let { probe(network, myIp, it.first, it.second) } == true ||
                    (round % 3 == 0 && (10915..10935).any { it != PROBE_PORT && probe(network, myIp, bikeIp, it, quiet = true) })
                if (!accepted && round == 1) log("[LINK] no answer yet. Keep the MotoPlay QR screen open on the dash.")
                Thread.sleep(if (accepted) 5_000 else minOf(1_000L * round, 5_000L))
            }
        } catch (_: InterruptedException) { /* stopped */ }
    }

    private fun probe(network: Network?, myIp: Inet4Address, host: Inet4Address, port: Int, quiet: Boolean = false): Boolean {
        if (!running) return false
        return try {
            val socket = network?.socketFactory?.createSocket() ?: Socket().apply { bind(InetSocketAddress(myIp, 0)) }
            socket.use { s ->
                s.connect(InetSocketAddress(host, port), if (quiet) 350 else 3_000)
                s.soTimeout = 5_000
                PxcFrame(PxcFrame.PROBE, "{\"phoneType\":\"Android\",\"packageName\":\"$CLIENT_PACKAGE\"}".toByteArray())
                    .write(s.getOutputStream())
                val reply = PxcFrame.read(s.getInputStream())
                val ok = reply?.cmd == PxcFrame.PROBE_REPLY && String(reply.payload).contains("true")
                log("[LINK] probe port $port: ${if (ok) "accepted" else "refused"}")
                ok
            }
        } catch (e: IOException) {
            if (!quiet) log("[LINK] probe port $port failed: ${e.message}")
            false
        }
    }

    private fun discover(): Pair<Inet4Address, Int>? {
        val nsd = context.getSystemService(NsdManager::class.java)
        val found = AtomicReference<Pair<Inet4Address, Int>?>(null)
        val done = CountDownLatch(1)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(type: String?, code: Int) { log("[LINK] discovery failed: $code"); done.countDown() }
            override fun onStopDiscoveryFailed(type: String?, code: Int) = Unit
            override fun onDiscoveryStarted(type: String?) = Unit
            override fun onDiscoveryStopped(type: String?) = Unit
            override fun onServiceLost(info: NsdServiceInfo?) = Unit
            @Suppress("DEPRECATION")
            override fun onServiceFound(info: NsdServiceInfo) {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo?, code: Int) { log("[LINK] resolve failed: $code") }
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        val host = i.host as? Inet4Address ?: return
                        if (found.compareAndSet(null, host to i.port)) done.countDown()
                    }
                })
            }
        }
        nsd.discoverServices("_EasyConn._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        try { done.await(12, TimeUnit.SECONDS) } finally {
            try { nsd.stopServiceDiscovery(listener) } catch (_: IllegalArgumentException) { /* never started */ }
        }
        return found.get()?.also { log("[LINK] discovery found port ${it.second}") }
    }

    // ---- serving the dash ----

    private fun acceptLoop(server: ServerSocket) {
        while (running) {
            val s = try { server.accept() } catch (e: IOException) {
                if (running) log("[LINK] accept ended: ${e.message}")
                return
            }
            clients += s
            log("[LINK] dash connected on ${server.localPort}")
            thread(name = "dash-${server.localPort}", isDaemon = true) {
                try {
                    s.tcpNoDelay = true
                    val input = BufferedInputStream(s.getInputStream())
                    if (server.localPort == PORT_CTRL) control(s, input) else media(input, s.getOutputStream())
                } catch (e: Exception) {
                    if (running) log("[LINK] port ${server.localPort} closed: ${e.message ?: e.javaClass.simpleName}")
                } finally {
                    closeQuietly(s); clients -= s
                }
            }
        }
    }

    private fun control(socket: Socket, input: InputStream) {
        val out = socket.getOutputStream()
        val handshake = Handshake(log)
        while (running) {
            val frame = PxcFrame.read(input) ?: return
            if (handshake.handle(frame, out)) thread(name = "dash-heartbeat", isDaemon = true) {
                try {
                    while (running && !socket.isClosed) { Thread.sleep(2_000); PxcFrame(PxcFrame.HEARTBEAT).write(out) }
                } catch (_: IOException) { /* socket closed, its reader reports it */ }
            }
        }
    }

    private fun media(input: InputStream, out: OutputStream) {
        val head = ByteArray(8)
        var sent = 0
        while (running) {
            if (!PxcFrame.readFully(input, head)) return
            val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val type = h.getShort(0).toInt()
            val body = ByteArray(h.getShort(2).toInt() and 0xFFFF)
            if (!PxcFrame.readFully(input, body)) return
            when (type) {
                16 -> {
                    if (body.size < 4) throw IOException("short picture request")
                    val b = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
                    val rawW = b.getShort(0).toInt() and 0xFFFF
                    val rawH = b.getShort(2).toInt() and 0xFFFF
                    val w = rawW and 0xFFF0
                    val hgt = rawH and 0xFFF0
                    val encoder = if (body.size >= 12) b.getInt(8) else 2
                    log("[LINK] dash asks for ${rawW}x$rawH, encoder=$encoder. Sending ${w}x$hgt")
                    if (w < 160 || hgt < 160) throw IOException("unusable picture size ${rawW}x$rawH")
                    source.onCanvas(w, hgt)
                    reply(out, 17, ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(if (encoder == 0) 2 else encoder).putShort(w.toShort()).putShort(hgt.toShort())
                        .put(if (body.size >= 30) body[29] else 0).array())
                }
                48 -> reply(out, 49, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(3).putInt(1).array())
                64 -> reply(out, 65)
                96 -> reply(out, 97, "{\"state\":0}".toByteArray())
                112 -> { source.onReaderAttached(); reply(out, 113) }
                114 -> {
                    // The dash waits for exactly one frame per request and gives up after about 9 s.
                    val frame = source.nextFrame(8_000) ?: throw IOException("no frame for 8 s")
                    out.write(ByteBuffer.allocate(4 + frame.size).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(frame.size).put(frame).array())
                    out.flush()
                    source.onFrameSent()
                    if (++sent == 1) { log("[LINK] first frame delivered"); onStatus("Map is on the dash") }
                }
                128 -> reply(out, 129)
                32 -> Unit // touch: the 450NK dash has no touchscreen
                else -> log("[LINK] unknown video request $type len=${body.size}")
            }
        }
    }

    private fun reply(out: OutputStream, type: Int, body: ByteArray = ByteArray(0)) {
        out.write(ByteBuffer.allocate(8 + body.size).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(type.toShort()).putShort(body.size.toShort()).putInt(0).put(body).array())
        out.flush()
    }

    // ---- addresses ----

    private fun links(n: Network) = context.getSystemService(ConnectivityManager::class.java).getLinkProperties(n)

    private fun ownAddress(n: Network): Inet4Address? =
        links(n)?.linkAddresses?.map { it.address }?.filterIsInstance<Inet4Address>()?.firstOrNull { !it.isLoopbackAddress }

    private fun gatewayOf(n: Network): Inet4Address? {
        val lp = links(n) ?: return null
        lp.routes.firstOrNull { it.isDefaultRoute }?.gateway?.let { if (it is Inet4Address && !it.isAnyLocalAddress) return it }
        // Wi-Fi Direct dashes give no default route. The group owner is always host .1
        val own = ownAddress(n) ?: return null
        val b = own.address.also { it[3] = 1 }
        return Inet4Address.getByAddress(b) as? Inet4Address
    }

    private fun closeQuietly(c: java.io.Closeable) { try { c.close() } catch (_: IOException) { /* closing anyway */ } }

    companion object {
        /** The dash only accepts the official app's package name in the probe. */
        const val CLIENT_PACKAGE = "com.cfmoto.cfmotointernational"
        private const val PORT_CTRL = 10922
        private const val PROBE_PORT = 10930
        private val PORTS = intArrayOf(10920, 10921, PORT_CTRL)
    }
}
