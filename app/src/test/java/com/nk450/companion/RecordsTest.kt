package com.nk450.companion

import com.nk450.companion.data.Fill
import com.nk450.companion.data.Fuel
import com.nk450.companion.data.TripPoint
import com.nk450.companion.map.LatLon
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.Pose
import com.nk450.companion.ride.TripLog
import com.nk450.companion.ride.TripRecorder
import com.nk450.companion.ui.Gpx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordsTest {
    private class Memory : TripLog {
        var meters = 0.0; var moving = 0L; var max = 0.0; var end = 0L; var points = 0; var deleted = 0; var begun = 0
        override fun begin(time: Long, battery: Int): Long { begun++; return begun.toLong() }
        override fun point(trip: Long, time: Long, at: LatLon, mps: Double) { points++ }
        override fun update(trip: Long, time: Long, meters: Double, movingMs: Long, maxMps: Double, battery: Int, charged: Boolean, dash: Boolean) {
            this.meters = meters; moving = movingMs; max = maxMps; end = time
        }
        override fun delete(trip: Long) { deleted++ }
    }
    private val home = LatLon(14.6781, 120.5404)
    private fun recorder(m: Memory) = TripRecorder(m, { 80 }, { false }, { false })
    private fun pose(at: LatLon, v: Double, acc: Float = 5f) = Pose(at, 0.0, v, 0, acc)

    @Test fun recordsDistanceTimeAndSpeed() {
        val m = Memory(); val r = recorder(m); var t = 0L
        repeat(60) { r.fix(pose(home, 0.0), t); t += 1000 }
        assertFalse(r.recording)
        for (i in 1..500) { r.fix(pose(MapMath.move(home, 0.0, i * 10.0), 10.0), t); t += 1000 }
        assertTrue(r.recording)
        assertTrue(r.finish())
        assertEquals(5000.0, m.meters, 30.0); assertEquals(500_000.0, m.moving.toDouble(), 5_000.0); assertEquals(10.0, m.max, 0.01)
    }

    @Test fun shortStopsKeepOneTripAndLongStopsEndIt() {
        val m = Memory(); val r = recorder(m); var t = 0L
        for (i in 1..100) { r.fix(pose(MapMath.move(home, 0.0, i * 10.0), 10.0), t); t += 1000 }
        val stop = MapMath.move(home, 0.0, 1000.0); val stoppedAt = t
        repeat(300) { assertFalse(r.fix(pose(stop, 0.0), t)); t += 1000 }
        for (i in 1..50) { r.fix(pose(MapMath.move(stop, 0.0, i * 10.0), 10.0), t); t += 1000 }
        assertEquals(1, m.begun)
        val moved = t; var ended = false
        repeat(700) { ended = r.tick(t) || ended; t += 1000 }
        assertTrue(ended); assertFalse(r.recording)
        assertEquals("ends when movement ended", moved.toDouble(), m.end.toDouble(), 2_000.0)
        assertEquals(150_000.0, m.moving.toDouble(), 5_000.0)
        assertTrue(stoppedAt < m.end)
    }

    @Test fun ignoresGpsWobbleJumpsAndTinyTrips() {
        val m = Memory(); val r = recorder(m); var t = 0L
        for (i in 1..200) { r.fix(pose(MapMath.move(home, i * 77.0, 15.0), 0.3), t); t += 1000 }
        assertFalse(r.recording)
        for (i in 1..15) { r.fix(pose(MapMath.move(home, 0.0, i * 10.0), 10.0), t); t += 1000 }
        assertFalse("150 m is not a trip", r.finish()); assertEquals(1, m.deleted)
        for (i in 1..100) { r.fix(pose(if (i == 50) MapMath.move(home, 90.0, 30_000.0) else MapMath.move(home, 0.0, i * 10.0), 10.0), t); t += 1000 }
        r.finish(); assertEquals(1000.0, m.meters, 30.0)
    }

    @Test fun fuelUseBetweenFullTanks() {
        val a = Fill(1, 0, 1000.0, 12.0, 700.0, true); val b = Fill(2, 0, 1100.0, 3.0, 180.0, false); val c = Fill(3, 0, 1300.0, 9.0, 540.0, true)
        val f = Fuel(listOf(c, a, b))
        assertEquals(25.0, f.kmPerLiter!!, 0.001); assertEquals(25.0, f.kmPerLiterAt(c)!!, 0.001); assertNull(f.kmPerLiterAt(b))
        assertEquals(1420.0 / 24 / 25, f.costPerKm!!, 0.001)
        assertEquals(250.0, f.rangeKm(1350.0, 12.0)!!, 0.001); assertEquals(0.0, f.rangeKm(9999.0, 12.0)!!, 0.001)
        assertNull(f.rangeKm(1350.0, null)); assertNull(Fuel(listOf(a)).kmPerLiter); assertNull(Fuel(emptyList()).rangeKm(1.0, 12.0))
        val d = Fill(4, 0, 1400.0, 2.0, 0.0, false)
        assertEquals("a partial fill adds range", 250.0, Fuel(listOf(a, b, c, d)).rangeKm(1400.0, 12.0)!!, 0.001)
    }

    @Test fun gpxHoldsEveryPoint() {
        val x = Gpx.write(listOf(TripPoint(0, home, 1.0), TripPoint(1000, home, 1.0)))
        assertEquals(2, Regex("<trkpt lat=\"14.678100\" lon=\"120.540400\">").findAll(x).count()); assertTrue(x.contains("1970-01-01T00:00:01Z"))
    }

    @Test fun nightFollowsTheSunInBataan() {
        // 27 December 2026 in Balanga: sunset is a little after 17:30 and sunrise about 06:20, Philippine time (UTC+8).
        fun at(h: Int, m: Int) = java.time.ZonedDateTime.of(2026, 12, 27, h, m, 0, 0, java.time.ZoneId.of("Asia/Manila")).toInstant().toEpochMilli()
        for ((h, m) in listOf(6 to 40, 12 to 0, 17 to 20)) assertFalse("$h:$m", com.nk450.companion.map.Sun.isDark(home, at(h, m)))
        for ((h, m) in listOf(0 to 0, 6 to 0, 17 to 55, 22 to 0)) assertTrue("$h:$m", com.nk450.companion.map.Sun.isDark(home, at(h, m)))
    }

    @Test fun clipsLinesToThePicture() {
        val c = com.nk450.companion.map.LabelLayer.clip(-10f, 5f, 30f, 5f, 0f, 0f, 20f, 10f)!!
        assertEquals(0f, c[0], 0.01f); assertEquals(20f, c[2], 0.01f)
        assertNull(com.nk450.companion.map.LabelLayer.clip(-10f, 15f, 30f, 15f, 0f, 0f, 20f, 10f))
    }

    @Test fun mapStylesAreValidXml() {
        for (night in listOf(true, false)) javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(com.nk450.companion.map.RideStyle(night).xml().byteInputStream())
    }

    @Test fun maintenanceByDistanceAndTime() {
        val day = 86_400_000L
        val t = com.nk450.companion.data.Task(1, "Chain", 500, 30, 1000.0, 0)
        fun at(km: Double?, d: Long) = com.nk450.companion.data.Upkeep(t, km, d * day)
        assertFalse(at(1200.0, 5).due); assertEquals("300 km left, 25 days left", at(1200.0, 5).words())
        assertTrue(at(1500.0, 5).due); assertTrue(at(1200.0, 31).due); assertTrue(at(1450.0, 5).soon); assertTrue(at(null, 40).due)
    }

    @Test fun oneWrongSpeedIsNotTheTopSpeed() {
        val m = Memory(); val r = recorder(m); var t = 0L
        for (i in 1..100) { r.fix(pose(MapMath.move(home, 0.0, i * 10.0), if (i == 50) 45.0 else 10.0), t); t += 1000 }
        r.finish(); assertEquals(10.0, m.max, 0.01)
    }

    @Test fun googleMapStaysOffTheDash() {
        val own = com.nk450.companion.map.DashMapKind.OWN; val google = com.nk450.companion.map.DashMapKind.GOOGLE
        val maps = com.nk450.companion.map.DashMaps
        assertFalse(BuildConfig.GOOGLE_MAPS_TFT_AUTHORIZED)
        assertEquals("nothing is implemented", setOf(own), maps.IMPLEMENTED)
        assertEquals(own, maps.choose(google, authorized = false))
        assertEquals("the flag alone changes nothing", own, maps.choose(google, authorized = true))
        assertEquals("an implementation alone changes nothing", own, maps.choose(google, authorized = false, implemented = setOf(own, google)))
        assertEquals(google, maps.choose(google, authorized = true, implemented = setOf(own, google)))
        assertEquals(own, maps.choose(own, authorized = true, implemented = setOf(own, google)))
    }
}
