// SPDX-License-Identifier: AGPL-3.0-or-later
// Derived from OpenCfMoto. Copyright (C) 2026 Alexandru and the OpenCfMoto contributors.
package com.nk450.companion.dash

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16-byte little-endian header: command, total length, command xor length, zero. Then the payload. */
class PxcFrame(val cmd: Int, val payload: ByteArray = ByteArray(0)) {

    fun toBytes(): ByteArray {
        val total = 16 + payload.size
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(cmd).putInt(total).putInt(cmd xor total).putInt(0).put(payload).array()
    }

    /** One write per frame, so the heartbeat thread can never split another frame. */
    fun write(out: OutputStream) { out.write(toBytes()); out.flush() }

    companion object {
        const val CHANNEL_CAR_CTRL = 0x10000
        const val CHANNEL_CAR_DATA = 0x20000
        const val CLIENT_INFO = 0x10010
        const val CLIENT_INFO_REPLY = 0x10011
        const val CHECK_SN = 0x103e0
        const val CHECK_SN_RESULT = 0x201c0
        const val TIME_SYNC = 0x10600
        const val HEARTBEAT = 0x70000000
        const val PROBE = 0x70000010
        const val PROBE_REPLY = 0x70000011
        private const val MAX_FRAME = 4 * 1024 * 1024

        /** Null at end of stream. Throws on a malformed frame. */
        fun read(input: InputStream): PxcFrame? {
            val h = ByteArray(16)
            if (!readFully(input, h)) return null
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val cmd = b.getInt(0)
            val total = b.getInt(4)
            if ((cmd xor total) != b.getInt(8) || total < 16 || total > MAX_FRAME) {
                throw IOException("bad frame header cmd=0x${cmd.toUInt().toString(16)} len=$total")
            }
            val payload = ByteArray(total - 16)
            if (!readFully(input, payload)) throw IOException("frame cut short")
            return PxcFrame(cmd, payload)
        }

        fun readFully(input: InputStream, buf: ByteArray): Boolean {
            var n = 0
            while (n < buf.size) {
                val r = input.read(buf, n, buf.size - n)
                if (r <= 0) return false
                n += r
            }
            return true
        }
    }
}
