// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion

import com.nk450.companion.map.AutoZoom
import com.nk450.companion.map.LatLon
import com.nk450.companion.map.MapMath
import com.nk450.companion.map.Pose
import com.nk450.companion.nav.Maneuver
import com.nk450.companion.nav.Navigator
import com.nk450.companion.nav.Route
import com.nk450.companion.nav.Router
import com.nk450.companion.nav.SharedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavTest {
    private val a = LatLon(14.6781, 120.5404)
    private val b = MapMath.move(a, 0.0, 1_000.0)
    private val c = MapMath.move(b, 90.0, 500.0)
    /** 1 km north, turn right, 500 m east. */
    private fun route() = Route(listOf(a, b, c), listOf(Maneuver(1, "", 0, 100.0, 0), Maneuver(10, "Rizal Street", 1, 50.0, 0), Maneuver(4, "", 2, 0.0, 0)))
    private fun pose(at: LatLon, bearing: Double, speed: Double = 12.0) = Pose(at, bearing, speed, 0, 4f)

    @Test fun countsDownToTheTurnThenToArrival() {
        val n = Navigator(route())
        val first = n.update(pose(MapMath.move(a, 0.0, 400.0), 0.0))
        assertEquals(10, first.next.type)
        assertEquals(600.0, first.toTurn, 2.0)
        assertEquals(1_100.0, first.metersLeft, 3.0)
        assertEquals(110.0, first.secondsLeft, 1.0)
        val second = n.update(pose(MapMath.move(b, 90.0, 100.0), 90.0))
        assertEquals(4, second.next.type)
        assertEquals(400.0, second.toTurn, 2.0)
        assertFalse(second.arrived)
        assertTrue(n.update(pose(MapMath.move(b, 90.0, 480.0), 90.0)).arrived)
    }

    @Test fun smallGpsErrorsDoNotTriggerANewRoute() {
        val n = Navigator(route())
        for (i in 1..30) n.update(pose(MapMath.move(MapMath.move(a, 0.0, i * 12.0), 90.0, if (i % 2 == 0) 15.0 else -15.0), 0.0))
        assertFalse(n.needsNewRoute)
    }

    @Test fun missingTheTurnAsksForANewRoute() {
        val n = Navigator(route())
        n.update(pose(b, 0.0))
        for (i in 1..8) n.update(pose(MapMath.move(b, 0.0, i * 12.0), 0.0))
        assertTrue(n.needsNewRoute)
    }

    @Test fun parkedNextToTheRoadDoesNotAskForANewRoute() {
        val n = Navigator(route())
        for (i in 1..20) n.update(pose(MapMath.move(a, 90.0, 70.0), 0.0, speed = 0.0))
        assertFalse(n.needsNewRoute)
    }

    @Test fun ridingBackwardsAsksForANewRoute() {
        val n = Navigator(route())
        for (i in 1..6) n.update(pose(MapMath.move(a, 0.0, 600.0 - i * 12), 180.0))
        assertTrue(n.needsNewRoute)
    }

    @Test fun readsARouteAnswer() {
        // Two points encoded with six decimals: 14.678100,120.540400 and 14.679100,120.540400.
        val shape = encode(listOf(LatLon(14.6781, 120.5404), LatLon(14.6791, 120.5404)))
        val r = Router.parse("""{"trip":{"legs":[{"shape":${org.json.JSONObject.quote(shape)},"maneuvers":[
            {"type":1,"time":9.5,"begin_shape_index":0,"street_names":["Capitol Drive"]},{"type":4,"time":0,"begin_shape_index":1}]}]}}""")
        assertEquals(14.6791, r.points[1].lat, 1e-9)
        assertEquals(111.2, r.meters, 0.5)
        assertEquals("Capitol Drive", r.maneuvers[0].street)
    }

    private fun encode(p: List<LatLon>): String {
        val out = StringBuilder(); var la = 0; var lo = 0
        fun put(d: Int) { var v = if (d < 0) (d shl 1).inv() else d shl 1; while (v >= 32) { out.append(((v and 31) or 32).plus(63).toChar()); v = v shr 5 }; out.append((v + 63).toChar()) }
        for (q in p) { val a = Math.round(q.lat * 1e6).toInt(); val b = Math.round(q.lon * 1e6).toInt(); put(a - la); put(b - lo); la = a; lo = b }
        return out.toString()
    }

    @Test fun turnsPullTheMapCloser() {
        fun at(m: Double) = AutoZoom.onRoute(50.0, m, 20_000.0, 120.0, 14.7)
        assertTrue(at(60.0) > at(150.0)); assertTrue(at(150.0) > at(5_000.0))
    }

    @Test fun sharedPinHasAnExactPosition() {
        for (t in listOf("https://maps.google.com/?q=14.6905,120.5452", "https://www.google.com/maps/search/14.6905,+120.5452?entry=tts",
            "https://www.google.com/maps/place/X/@14.1,120.1,17z/data=!3m1!4b1!4m6!3d14.6905!4d120.5452", "geo:14.6905,120.5452", "geo:0,0?q=14.6905,120.5452(Home)", "14.6905, 120.5452")) {
            assertEquals(t, LatLon(14.6905, 120.5452), SharedPlace.parse(t)!!.at)
        }
        assertEquals("Home", SharedPlace.parse("geo:0,0?q=14.6905,120.5452(Home)")!!.name)
    }

    @Test fun sharedPlaceWithoutPositionBecomesASearch() {
        val p = SharedPlace.parse("Jollibee Balanga\nMHGR+5C, Capitol Drive, Balanga, 2100 Bataan, Philippines\nhttps://maps.app.goo.gl/AbC123")!!
        assertNull(p.at)
        assertEquals("https://maps.app.goo.gl/AbC123", p.link)
        assertEquals("Jollibee Balanga, Balanga, Bataan", p.searches()[0])
        val q = SharedPlace.readLink("https://maps.google.com?q=Jollibee,+Capitol+Drive,+Balanga,+2100+Bataan&ftid=0x1:0x2")
        assertEquals("Jollibee, Balanga, Bataan", q.searches()[0])
    }

    /** The centre of the visible map can be far from the place, so it must not be used as the destination. */
    @Test fun mapCentreIsNotThePlace() = assertNull(SharedPlace.readLink("https://www.google.com/maps/place/Jollibee/@14.1,120.1,17z").at)

    @Test fun onlyGoogleMapsLinksAreFollowed() {
        assertTrue(SharedPlace.allowed("https://maps.app.goo.gl/x"))
        assertFalse(SharedPlace.allowed("http://maps.app.goo.gl/x"))
        assertFalse(SharedPlace.allowed("https://google.com.evil.example/x"))
        assertFalse(SharedPlace.allowed("https://192.168.1.1/x"))
    }
}
