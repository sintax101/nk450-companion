// SPDX-License-Identifier: AGPL-3.0-or-later
// Derived from OpenCfMoto. Copyright (C) 2026 Alexandru and the OpenCfMoto contributors.
package com.nk450.companion.dash

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Handler
import android.os.Looper

/** Joins the dash's Wi-Fi access point and keeps asking for it again if it disappears. */
class BikeWifi(context: Context, private val log: (String) -> Unit) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var active = false
    private var joinedOnce = false
    private var attempts = 0

    fun join(qr: QrData, onJoined: (Network) -> Unit, onLost: () -> Unit) {
        leave()
        active = true; joinedOnce = false; attempts = 0
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(WifiNetworkSpecifier.Builder().setSsid(qr.ssid).setWpa2Passphrase(qr.pwd).build())
            .build()
        log("[WIFI] asking to join ${qr.ssid}. Approve the Android prompt if it appears.")
        request(request, onJoined, onLost)
    }

    private fun request(request: NetworkRequest, onJoined: (Network) -> Unit, onLost: () -> Unit) {
        callback?.let { unregister(it) }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!active) return
                joinedOnce = true; attempts = 0
                cm.bindProcessToNetwork(network) // map tiles use the cellular network explicitly
                log("[WIFI] joined")
                onJoined(network)
            }
            override fun onLost(network: Network) {
                if (!active) return
                log("[WIFI] lost")
                cm.bindProcessToNetwork(null)
                onLost()
                retry(request, onJoined, onLost)
            }
            override fun onUnavailable() {
                if (!active) return
                log("[WIFI] not available: bike off, out of range, or the prompt was not approved")
                retry(request, onJoined, onLost)
            }
        }
        callback = cb
        cm.requestNetwork(request, cb, handler, if (joinedOnce) 12_000 else 90_000)
    }

    private fun retry(request: NetworkRequest, onJoined: (Network) -> Unit, onLost: () -> Unit) {
        attempts++
        val delay = if (!joinedOnce) 4_000L else if (attempts == 1) 300L else minOf(2_500L * (attempts - 1), 15_000L)
        handler.postDelayed({ if (active) request(request, onJoined, onLost) }, delay)
    }

    fun leave() {
        active = false
        handler.removeCallbacksAndMessages(null)
        callback?.let { unregister(it) }
        callback = null
        cm.bindProcessToNetwork(null)
    }

    private fun unregister(cb: ConnectivityManager.NetworkCallback) {
        try { cm.unregisterNetworkCallback(cb) } catch (_: IllegalArgumentException) { /* already gone */ }
    }
}
