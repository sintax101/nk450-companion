// SPDX-License-Identifier: AGPL-3.0-or-later
// Derived from OpenCfMoto (PxcHandshake, BikeProfile, RsaKeys, HuTimeSync).
// Copyright (C) 2026 Alexandru and the OpenCfMoto contributors.
package com.nk450.companion.dash

import android.os.Build
import org.json.JSONObject
import java.io.OutputStream
import java.security.KeyPairGenerator
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher

/** Answers the dash's control messages. The phone is the server, the dash drives the exchange. */
class Handshake(private val log: (String) -> Unit) {
    private val phoneUuid = UUID.randomUUID().toString()
    private val keys by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair() }
    private val seen = HashSet<Int>()

    /** Returns true when the frame selected a channel, which then needs its own heartbeat. */
    fun handle(frame: PxcFrame, out: OutputStream): Boolean {
        when (frame.cmd) {
            PxcFrame.CHANNEL_CAR_CTRL, PxcFrame.CHANNEL_CAR_DATA -> {
                log("[LINK] dash opened channel 0x${frame.cmd.toString(16)}")
                PxcFrame(frame.cmd + 1).write(out)
                return true
            }
            PxcFrame.CLIENT_INFO -> clientInfo(frame, out)
            PxcFrame.CHECK_SN -> {
                val sn = try { JSONObject(String(frame.payload)).optString("sn") } catch (_: org.json.JSONException) { "" }
                PxcFrame(frame.cmd + 1).write(out)
                val ok = JSONObject().put("isOk", true).put("errCode", 0).put("errMsg", "")
                    .put("id", sn).put("client_set", "easy_conn")
                PxcFrame(PxcFrame.CHECK_SN_RESULT, ok.toString().toByteArray()).write(out)
                log("[LINK] serial check answered")
            }
            PxcFrame.TIME_SYNC -> PxcFrame(frame.cmd + 1, timeSyncReply(frame.payload)).write(out)
            PxcFrame.HEARTBEAT -> PxcFrame(frame.cmd + 1).write(out)
            PxcFrame.HEARTBEAT + 1, PxcFrame.CHECK_SN_RESULT + 1 -> Unit
            else -> {
                // Every other request is acknowledged with command + 1 and no body.
                if (seen.add(frame.cmd)) log("[LINK] acknowledged 0x${frame.cmd.toUInt().toString(16)} len=${frame.payload.size}")
                PxcFrame(frame.cmd + 1).write(out)
            }
        }
        return false
    }

    private fun clientInfo(frame: PxcFrame, out: OutputStream) {
        val info = JSONObject(String(frame.payload))
        // Only fields that identify the dash type. HUID and serials stay out of the log.
        val shown = listOf("HUName", "sdkVersion", "version_name", "package_name", "channel", "supportFunction", "supportScreenTouch")
            .joinToString { "$it=${info.opt(it)}" }
        log("[LINK] dash info: $shown")
        val huid = info.optString("HUID").ifEmpty { info.optString("huid") }
        val reply = JSONObject()
            .put("pxcVersion", "1.0.2").put("phoneUUID", phoneUuid)
            .put("phoneBrand", Build.BRAND).put("phoneModel", Build.MODEL)
            .put("phoneOsVersion", Build.VERSION.SDK_INT.toString()).put("phoneOs", "Android")
            .put("package", DashServer.CLIENT_PACKAGE).put("versionCode", 126).put("token", 0)
            .put("pubkey", Base64.getEncoder().encodeToString(keys.public.encoded))
            .put("encryptedHUID", if (huid.isEmpty()) "" else sign(huid))
            .put("bluetoothName", "NK450 Companion").put("supportH264IFrame", true)
            .put("supportFunction", supportFunction(info))
            .put("supportSyncCorrectTime", false).put("appVersionFingerPrint", "nk450-companion")
        PxcFrame(PxcFrame.CLIENT_INFO_REPLY, reply.toString().toByteArray()).write(out)
    }

    /** CFDL16 dashes with SDK 0.9.29 expect 0. The other known CFMoto families expect 128. */
    private fun supportFunction(info: JSONObject): Int {
        val oldFamily = info.optString("sdkVersion").startsWith("0.9.29") ||
            info.optString("HUName").startsWith("CFDL16") || info.optString("channel").trim() == "37416"
        val value = if (oldFamily) 0 else 128
        log("[LINK] replying with supportFunction=$value")
        return value
    }

    private fun sign(huid: String): String {
        val c = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.ENCRYPT_MODE, keys.private) }
        return Base64.getEncoder().encodeToString(c.doFinal(huid.toByteArray()))
    }

    companion object {
        /** Echo the dash's own time unless it is missing or 1970, then send the phone's time. */
        fun timeSyncReply(request: ByteArray, now: Date = Date()): ByteArray {
            val out = request.copyOf(maxOf(45, request.size))
            val year = if (request.size >= 20) String(request, 16, 4, Charsets.US_ASCII).toIntOrNull() else null
            if (year == null || year in 1969..1971) {
                val text = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(now) + "000000"
                text.toByteArray(Charsets.US_ASCII).copyInto(out, 16)
            }
            return out
        }
    }
}
