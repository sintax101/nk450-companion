// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion

import com.nk450.companion.dash.Handshake
import com.nk450.companion.dash.PxcFrame
import com.nk450.companion.dash.QrData
import com.nk450.companion.map.AutoZoom
import com.nk450.companion.map.Camera
import com.nk450.companion.map.LatLon
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.Pose
import com.nk450.companion.ride.ScreenOffReport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class CoreTest {
    @Test fun frameSurvivesRoundTrip() {
        val back = PxcFrame.read(ByteArrayInputStream(PxcFrame(0x10010, "hello".toByteArray()).toBytes()))!!
        assertEquals(0x10010, back.cmd)
        assertArrayEquals("hello".toByteArray(), back.payload)
    }

    @Test(expected = IOException::class) fun damagedFrameIsRejected() {
        val bytes = PxcFrame(0x10010).toBytes().also { it[8] = 99 }
        PxcFrame.read(ByteArrayInputStream(bytes))
    }

    @Test fun pairingCodeIsParsedAndPasswordHidden() {
        val qr = QrData.parse("http://www.carbit.com.cn/x?modelid=37416&action=1&ssid=CFMOTO-1&pwd=12345678&mac=AABBCCDDEEFF")!!
        assertEquals("CFMOTO-1", qr.ssid)
        assertEquals("aa:bb:cc:dd:ee:ff", qr.mac)
        assertFalse(qr.preferP2p)
        assertFalse(qr.toString().contains("12345678"))
        assertTrue(QrData.parse("http://x?ssid=DIRECT-CF-1&pwd=12345678&action=8")!!.preferP2p)
        assertNull(QrData.parse("https://example.com/app"))
    }

    @Test fun dashTimeIsEchoedUnlessItIs1970() {
        fun request(text: String) = ByteArray(45).also { text.toByteArray().copyInto(it, 16) }
        val good = request("2026-12-27 10:00:00.000000000")
        assertArrayEquals(good, Handshake.timeSyncReply(good))
        assertFalse(String(Handshake.timeSyncReply(request("1970-01-01 00:00:00.000000000")), 16, 4) == "1970")
    }

    @Test fun movingAndMeasuringAgree() {
        val a = LatLon(14.6781, 120.5404)
        assertEquals(500.0, MapMath.distance(a, MapMath.move(a, 73.0, 500.0)), 0.5)
    }

    @Test fun tileNumbersMatchTheStandardFormula() {
        // Greenwich and the equator sit at the exact centre of the world map.
        assertEquals(128.0, MapMath.worldX(0.0, 0), 1e-9)
        assertEquals(128.0, MapMath.worldY(0.0, 0), 1e-9)
    }

    @Test fun turnsTakeTheShortWay() {
        assertEquals(20.0, MapMath.turn(350.0, 10.0), 1e-9)
        assertEquals(-20.0, MapMath.turn(10.0, 350.0), 1e-9)
    }

    @Test fun mapMovesBetweenFixesButStopsWhenGpsIsLost() {
        val p = Pose(LatLon(14.6781, 120.5404), 90.0, 10.0, 0, 3f)
        assertEquals(10.0, MapMath.distance(p.at, Camera().view(p, 1_000).first), 0.1)
        assertEquals(15.0, MapMath.distance(p.at, Camera().view(p, 60_000).first), 0.1)
    }

    @Test fun slowIsCloserThanFast() {
        val z = listOf(0.0, 20.0, 40.0, 60.0, 80.0, 110.0, 150.0).map { AutoZoom.target(it, null, 200.0, 14.7) }
        assertEquals(17.8, z.first(), 1e-9)
        assertEquals(15.1, z.last(), 1e-9)
        assertEquals(z.sortedDescending(), z)
    }

    @Test fun nearDestinationZoomsInAndFarZoomsOut() {
        fun at(m: Double) = AutoZoom.target(60.0, m, 200.0, 14.7)
        val z = listOf(20.0, 100.0, 300.0, 1_000.0, 5_000.0, 50_000.0).map(::at)
        assertEquals(z.sortedDescending(), z)
        assertEquals(AutoZoom.MAX, z.first(), 1e-9)
        assertEquals(AutoZoom.forSpeed(60.0) - 1.0, z.last(), 1e-9)
    }

    @Test fun zoomGlidesInsteadOfJumping() {
        val a = AutoZoom(); a.next(17.8, 0)
        assertTrue(a.next(15.0, 100) > 17.7)
        var z = 0.0
        for (t in 200..15_000L step 100) z = a.next(15.0, t)
        assertEquals(15.0, z, 0.05)
    }

    @Test fun tileLevelDoesNotFlipBackAndForth() {
        assertEquals(16, AutoZoom.tileLevel(16, 17.2))
        assertEquals(17, AutoZoom.tileLevel(17, 17.0))
        assertEquals(17, AutoZoom.tileLevel(16, 17.5))
    }

    @Test fun lockedTestPassesWhenEverythingKeepsRunning() {
        val r = ScreenOffReport().apply { screenOff(0) }
        for (t in 100..600_000L step 100) { r.frameDrawn(t); r.frameSent(t); if (t % 1000 == 0L) r.fix(t, 11.0) }
        assertTrue(r.screenOn(600_000, true)!!.startsWith("PASSED: 10 minutes"))
    }

    @Test fun lockedTestFailsWhenTheMapFreezes() {
        val r = ScreenOffReport().apply { screenOff(0) }
        for (t in 1000..60_000L step 1000) { r.fix(t, 11.0); if (t < 30_000) r.frameDrawn(t) }
        assertTrue(r.screenOn(60_000, false)!!.startsWith("FAILED"))
    }
}
