// SPDX-License-Identifier: AGPL-3.0-or-later
// Derived from OpenCfMoto. Copyright (C) 2026 Alexandru and the OpenCfMoto contributors.
package com.nk450.companion.dash

import java.net.URLDecoder

/** Connection details from the MotoPlay pairing QR code. */
data class QrData(
    val ssid: String,
    val pwd: String,
    val mac: String?,
    val action: Int,
    val modelId: String?,
) {
    val supportsAp get() = (action and 3) != 0
    val supportsP2p get() = (action and 8) != 0
    val preferP2p get() = (supportsP2p && !supportsAp) || ssid.startsWith("DIRECT-", ignoreCase = true)

    /** The password must never reach the log. */
    override fun toString() = "QrData(ssid=$ssid, action=$action, modelId=$modelId)"

    companion object {
        fun parse(raw: String): QrData? {
            val q = raw.trim().substringAfter('?', "").substringBefore('#').split('&')
                .filter { it.contains('=') }
                .associate { part ->
                    val value = part.substringAfter('=')
                    part.substringBefore('=').lowercase() to
                        try { URLDecoder.decode(value, "UTF-8") } catch (_: IllegalArgumentException) { value }
                }
            val ssid = q["ssid"]?.trim().orEmpty()
            val pwd = q["pwd"].orEmpty()
            if (ssid.isEmpty() || pwd.length < 8) return null
            val hex = q["mac"].orEmpty().filter { it.isLetterOrDigit() }.lowercase()
            val mac = if (hex.length == 12) hex.chunked(2).joinToString(":") else null
            return QrData(ssid, pwd, mac, q["action"]?.toIntOrNull() ?: 0, q["modelid"])
        }
    }
}
