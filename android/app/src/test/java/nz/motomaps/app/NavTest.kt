package nz.motomaps.app

import nz.motomaps.app.data.Gpx
import nz.motomaps.app.data.Ride
import nz.motomaps.app.data.RouteBuilder
import nz.motomaps.app.data.Valhalla
import nz.motomaps.app.nav.*
import org.junit.Assert.*
import org.junit.Test

class NavTest {
    /** A 10 km line heading east from Wellington-ish, with a turn at 5 km heading north for 5 km. */
    private fun lRoute(): NavRoute {
        val pts = ArrayList<LatLng>()
        val lat0 = -41.0
        val lng0 = 175.0
        val dLng = 100.0 / (111_320 * Math.cos(Math.toRadians(lat0)))   // 100 m east
        val dLat = 100.0 / 111_320                                       // 100 m north
        for (i in 0..50) pts.add(LatLng(lat0, lng0 + i * dLng))
        for (i in 1..50) pts.add(LatLng(lat0 + i * dLat, lng0 + 50 * dLng))
        return NavRoute(
            rideId = "t", rideName = "Test", shape = Polyline.encode(pts),
            maneuvers = listOf(Maneuver(50, 15, "Turn left onto North Road."), Maneuver(100, 4, "You have arrived.")),
            stops = listOf(Stop(0, "Start"), Stop(50, "Corner", night = true), Stop(100, "Finish")),
            distance = 10_000.0, duration = 600.0, builtAt = 0, source = "valhalla",
        )
    }

    @Test fun polylineRoundTrip() {
        val pts = listOf(LatLng(-41.28646, 174.77624), LatLng(-41.3, 174.8), LatLng(-36.84846, 174.76334))
        val back = Polyline.decode(Polyline.encode(pts, 6), 6)
        assertEquals(pts.size, back.size)
        pts.zip(back).forEach { (a, b) -> assertEquals(a.lat, b.lat, 1e-6); assertEquals(a.lng, b.lng, 1e-6) }
        // Google's documented example, precision 5
        val g = Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5)
        assertEquals(38.5, g[0].lat, 1e-5); assertEquals(-120.2, g[0].lng, 1e-5)
        assertEquals(43.252, g[2].lat, 1e-5); assertEquals(-126.453, g[2].lng, 1e-5)
    }

    @Test fun routeLengthIsAboutTenKm() {
        assertEquals(10_000.0, lRoute().length, 30.0)
    }

    @Test fun followsTheLineAndGivesNextTurn() {
        val r = lRoute()
        val nav = Navigator(r, StartFrom.Here)
        // 2 km along, 10 m to the side
        val p = Geo.interpolate(r.points[20], r.points[20], 0.0)
        val s = nav.update(Fix(p.lat + 10.0 / 111_320, p.lng, speed = 25.0))
        assertFalse(s.offRoute)
        assertEquals(2000.0, s.progress, 15.0)
        assertEquals("Turn left onto North Road.", s.next?.text)
        assertEquals(3000.0, s.distanceToNext, 20.0)
        assertEquals("Corner", s.nextStop?.name)
        assertEquals(1, s.day)
    }

    @Test fun afterTheCornerItIsDayTwoAndHeadingForTheFinish() {
        val r = lRoute()
        val nav = Navigator(r)
        for (i in 0..70 step 5) nav.update(Fix(r.points[i].lat, r.points[i].lng))
        val s = nav.update(Fix(r.points[70].lat, r.points[70].lng))
        assertEquals(7000.0, s.progress, 15.0)
        assertEquals(2, s.day)
        assertEquals("Finish", s.nextStop?.name)
        assertEquals(4, s.next?.type)
    }

    @Test fun warnsWhenOffRouteAfterAFewFixesAndRecovers() {
        val r = lRoute()
        val nav = Navigator(r, StartFrom.Here)
        nav.update(Fix(r.points[10].lat, r.points[10].lng))
        val off = 300.0 / 111_320
        var s = nav.update(Fix(r.points[12].lat - off, r.points[12].lng))
        assertFalse("one bad fix is not enough", s.offRoute)
        s = nav.update(Fix(r.points[13].lat - off, r.points[13].lng))
        s = nav.update(Fix(r.points[14].lat - off, r.points[14].lng))
        assertTrue(s.offRoute)
        assertEquals(300.0, s.distanceToLine, 15.0)
        assertEquals(0.0, s.bearingToLine!!, 2.0) // the line is due north
        // the plan's progress stays where we left it
        assertEquals(1000.0, s.progress, 15.0)
        s = nav.update(Fix(r.points[16].lat, r.points[16].lng))
        assertFalse(s.offRoute)
        assertEquals(1600.0, s.progress, 15.0)
    }

    @Test fun finishes() {
        val r = lRoute()
        val nav = Navigator(r)
        for (i in 0..100 step 10) nav.update(Fix(r.points[i].lat, r.points[i].lng))
        assertTrue(nav.update(Fix(r.points[100].lat, r.points[100].lng)).finished)
    }

    @Test fun simulatorDrivesTheWholeRoute() {
        val r = lRoute()
        val sim = Simulator(r)
        val nav = Navigator(r)
        var s: NavState? = null
        var off = false
        repeat(2000) { s = nav.update(sim.step(it * 1000L)); if (s.offRoute) off = true }
        assertFalse(off)
        assertTrue(s!!.finished)
    }

    @Test fun readsTheWebsitesGpx() {
        val gpx = """<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="MotoMaps" xmlns="http://www.topografix.com/GPX/1/1">
  <metadata><name>Rimutakas loop</name></metadata>
  <rte>
    <name>Rimutakas loop</name>
    <rtept lat="-41.286460" lon="174.776236"><name>Wellington</name></rtept>
    <rtept lat="-41.120000" lon="175.330000"><name>Martinborough</name><type>overnight</type></rtept>
    <rtept lat="-40.950000" lon="175.660000"><name>Masterton</name></rtept>
  </rte>
  <trk><name>Rimutakas loop</name><trkseg>
      <trkpt lat="-41.286460" lon="174.776236"/>
      <trkpt lat="-41.200000" lon="175.000000"/>
      <trkpt lat="-40.950000" lon="175.660000"/>
  </trkseg></trk>
</gpx>"""
        val ride = Gpx.parse(gpx.byteInputStream(), "file", "g1")
        assertEquals("Rimutakas loop", ride.name)
        assertEquals(3, ride.wps.size)
        assertTrue(ride.wps[1].night)
        assertEquals(2, ride.days)
        assertEquals(3, ride.referenceLine().size)
    }

    @Test fun readsTheWebsitesSavedRide() {
        val json = """{"id":"r1","name":"Coromandel","wps":[{"lat":-36.8,"lng":175.0,"name":"A"},{"lat":-36.9,"lng":175.5,"name":"B","night":true},{"lat":-37.0,"lng":175.8,"name":"C","fuel":true}],"mode":"twisty","dist":120000,"time":7200,"line":"_p~iF~ps|U_ulLnnqC","created":1,"saved":2,"ver":3,"open":[false,false]}"""
        val r = Ride.fromWebJson(json)!!
        assertEquals("twisty", r.mode)
        assertTrue(r.wps[2].fuel)
        assertEquals(2, r.referenceLine().size)
    }

    @Test fun valhallaAnswerBecomesARoute() {
        val leg1 = Polyline.encode(listOf(LatLng(-41.0, 175.0), LatLng(-41.0, 175.01), LatLng(-41.0, 175.02)))
        val leg2 = Polyline.encode(listOf(LatLng(-41.0, 175.02), LatLng(-41.01, 175.02)))
        val answer = """{"trip":{"summary":{"length":2.8,"time":200},"legs":[
          {"shape":"$leg1","maneuvers":[{"type":1,"instruction":"Head east.","begin_shape_index":0},
             {"type":4,"instruction":"You have arrived at B.","begin_shape_index":2}]},
          {"shape":"$leg2","maneuvers":[{"type":2,"instruction":"Head south.","begin_shape_index":0},
             {"type":10,"instruction":"Turn right onto Main Road.","verbal_pre_transition_instruction":"Turn right onto Main Road.","street_names":["Main Road"],"begin_shape_index":1},
             {"type":4,"instruction":"You have arrived at C.","begin_shape_index":1}]}]}}"""
        val ride = Ride("x", "X", listOf(
            nz.motomaps.app.data.Waypoint(-41.0, 175.0, "A"),
            nz.motomaps.app.data.Waypoint(-41.0, 175.02, "B", night = true),
            nz.motomaps.app.data.Waypoint(-41.01, 175.02, "C")))
        val r = Valhalla.parse(answer, ride, "twisty")
        assertEquals(4, r.points.size)
        assertEquals(listOf(0, 2, 3), r.stops.map { it.index })
        assertEquals(listOf(10, 4), r.maneuvers.map { it.type })
        assertEquals(3, r.maneuvers[0].index)
        assertEquals("Main Road", r.maneuvers[0].street)
        assertEquals(2800.0, r.distance, 0.1)
        // request uses the website's route style settings
        assertTrue(Valhalla.request(ride.wps, "twisty").contains("\"use_primary\":0.2"))
        assertTrue(Valhalla.request(ride.wps, "fast").contains("\"costing\":\"auto\""))
        // instructions, not bare maneuvers, or Valhalla leaves the turn text out
        assertTrue(Valhalla.request(ride.wps, "fast").contains("\"directions_type\":\"instructions\""))
    }

    @Test fun matchSpotsADifferentRoute() {
        val r = lRoute().points
        assertEquals(1.0, RouteBuilder.match(r, r), 0.001)
        val elsewhere = r.map { LatLng(it.lat + 0.01, it.lng) } // ~1 km north
        assertTrue(RouteBuilder.match(r, elsewhere) < 0.5)
    }

    @Test fun samplesAlongALineWithHeadings() {
        val r = lRoute()
        val (pts, hdg) = RouteBuilder.sampleAlong(r.points, 2500.0)
        assertEquals(5, pts.size) // start, 2.5, 5 (corner), 7.5 km, finish
        assertEquals(90.0, hdg[1], 2.0)   // heading east
        assertEquals(0.0, hdg[3], 2.0)    // heading north
    }

    @Test fun infoBoxesNeverShowTheSameThing() {
        for (a in InfoKind.entries) for (b in InfoKind.entries) if (a != b) {
            assertNotEquals(b, RideInfo.cycle(a, b, +1))
            assertNotEquals(b, RideInfo.cycle(a, b, -1))
        }
        // swiping through every option skips only the other box's
        var k = InfoKind.NEXT_STOP_KM
        val seen = HashSet<InfoKind>()
        repeat(InfoKind.entries.size - 1) { seen.add(k); k = RideInfo.cycle(k, InfoKind.DAY_END_ARRIVAL, +1) }
        assertEquals(InfoKind.entries.toSet() - InfoKind.DAY_END_ARRIVAL, seen)
    }

    @Test fun infoValues() {
        val r = lRoute()  // 10 km, 600 s, overnight at 5 km ("Corner")
        val nav = Navigator(r, StartFrom.Here)
        val s = nav.update(Fix(r.points[20].lat, r.points[20].lng))   // 2 km along
        val zone = java.time.ZoneId.of("Pacific/Auckland")
        val noon = java.time.ZonedDateTime.of(2026, 12, 20, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("3.0 km", RideInfo.value(InfoKind.NEXT_STOP_KM, r, s, noon, zone).value)
        assertEquals("next via point", RideInfo.value(InfoKind.NEXT_STOP_KM, r, s, noon, zone).label)
        assertEquals("3 min", RideInfo.value(InfoKind.NEXT_STOP_TIME, r, s, noon, zone).value)
        // 3 km to tonight's stop at 60 s/km -> 12:03 pm
        val day = RideInfo.value(InfoKind.DAY_END_ARRIVAL, r, s, noon, zone)
        assertEquals("12:03 pm", day.value)
        assertEquals("arrive day's end", day.label)
        assertEquals("12:08 pm", RideInfo.value(InfoKind.FINISH_ARRIVAL, r, s, noon, zone).value)
        assertEquals("8.0 km", RideInfo.value(InfoKind.FINISH_KM, r, s, noon, zone).value)
    }

    @Test fun turnAngleComesFromTheRoad() {
        val r = lRoute() // east, then a left turn to head north
        assertEquals(-90.0, r.turnAngle(r.maneuvers[0]), 3.0)
        val sign = nz.motomaps.app.ui.turnSign(r, r.maneuvers[0])
        assertTrue(sign is nz.motomaps.app.ui.TurnSign.Arrow)
        assertEquals(-90.0, (sign as nz.motomaps.app.ui.TurnSign.Arrow).angle, 3.0)
        assertEquals(nz.motomaps.app.ui.TurnSign.Arrive, nz.motomaps.app.ui.turnSign(r, r.maneuvers[1]))
    }

    @Test fun roundaboutKeepsItsExitNumber() {
        val r = lRoute().let { it.copy(maneuvers = listOf(Maneuver(48, 26, "Enter the roundabout", exitCount = 2), Maneuver(52, 27, "Exit"))) }
        val a = nz.motomaps.app.ui.turnSign(r, r.maneuvers[0]) as nz.motomaps.app.ui.TurnSign.Roundabout
        val b = nz.motomaps.app.ui.turnSign(r, r.maneuvers[1]) as nz.motomaps.app.ui.TurnSign.Roundabout
        assertEquals(2, a.exit)
        assertEquals(a, b)               // still shows the same roundabout once you're on it
        assertEquals(-90.0, a.angle, 5.0) // leaves heading north: a left exit
    }

    private fun at(r: NavRoute, i: Int, northM: Double = 0.0) =
        Fix(r.points[i].lat + northM / 111_320, r.points[i].lng)

    @Test fun waypointsDisappearOnceReached() {
        val r = lRoute()
        val nav = Navigator(r)
        var s = nav.update(at(r, 0))
        assertEquals(setOf(0), s.reached)
        assertEquals(1, s.target)
        for (i in 0..55 step 5) s = nav.update(at(r, i))
        assertEquals(setOf(0, 1), s.reached)
        assertEquals(2, s.target)
    }

    @Test fun neverSkipsAWaypointByItself() {
        val r = lRoute()
        val nav = Navigator(r)
        for (i in 0..40 step 5) nav.update(at(r, i))
        // Cut the corner: jump onto the second leg, 2 km past the waypoint, and keep going.
        var s = nav.update(at(r, 70))
        for (i in 71..75) s = nav.update(at(r, i))
        assertTrue("past an unreached waypoint counts as off route", s.offRoute)
        assertEquals(1, s.target)
        assertEquals("Corner", s.nextStop?.name)
        assertTrue(s.progress < 5100)
        assertEquals(2500.0, s.distanceToTarget, 30.0)
        assertEquals(180.0, s.bearingToTarget!!, 2.0)   // the corner is due south of us
    }

    @Test fun skippingAWaypointOnlyWhenAsked() {
        val r = lRoute()
        val nav = Navigator(r)
        for (i in 0..40 step 5) nav.update(at(r, i))
        nav.update(at(r, 70))
        assertTrue(nav.skip())
        var s = nav.update(at(r, 71))
        s = nav.update(at(r, 72))
        assertFalse(s.offRoute)
        assertEquals(7200.0, s.progress, 20.0)
        assertEquals(2, s.target)
        assertFalse("the finish can't be skipped", nav.skip())
    }

    @Test fun goingBackTheWayYouCameIsWrongWay() {
        val r = lRoute()
        val nav = Navigator(r)
        for (i in 0..30) nav.update(at(r, i))
        var s = nav.update(at(r, 29))
        assertFalse(s.wrongWay)
        for (i in 28 downTo 25) s = nav.update(at(r, i))
        assertTrue(s.wrongWay)
        assertTrue(s.offRoute)
        for (i in 26..32) s = nav.update(at(r, i))
        assertFalse(s.offRoute)
    }

    @Test fun startFromTheStartPointsYouThereFirst() {
        val r = lRoute()
        val s = Navigator(r).update(at(r, 20, northM = 500.0))
        assertTrue(s.offRoute)
        assertEquals(0, s.target)
    }

    @Test fun startFromHereJoinsTheRouteWhereYouAre() {
        val r = lRoute()
        val nav = Navigator(r, StartFrom.Here)
        var s = nav.update(at(r, 20, northM = 15.0))
        assertFalse(s.offRoute)
        assertEquals(2000.0, s.progress, 20.0)
        assertEquals(1, s.target)
        assertEquals(setOf(0), s.reached)
    }

    @Test fun overnightStopEndsTheDayAndDayTwoStartsThere() {
        val r = lRoute()
        val nav = Navigator(r)
        var s = nav.update(at(r, 0))
        assertNull(s.dayEnded)
        for (i in 0..52) s = nav.update(at(r, i))
        assertEquals(1, s.dayEnded)
        for (i in 53..85) s = nav.update(at(r, i))
        assertEquals("still offered a bit further on", 1, s.dayEnded)
        for (i in 86..100) s = nav.update(at(r, i))
        assertNull("gone once the next waypoint is reached", s.dayEnded)

        val day2 = Navigator(r, StartFrom.Day(2))
        s = day2.update(at(r, 50))
        assertFalse(s.offRoute)
        assertEquals(2, s.day)
        assertEquals(2, s.target)
        assertEquals(setOf(0, 1), s.reached)
    }

    @Test fun readsLanesFromTheOsrmStyleAnswer() {
        val text = """{"routes":[{"legs":[{"steps":[{"intersections":[{"location":[174.78,-41.28],
            "lanes":[{"indications":["left"],"valid":false,"active":false},
                     {"indications":["straight","right"],"valid_indication":"right","valid":true,"active":false},
                     {"indications":["right"],"valid_indication":"right","valid":true,"active":true}]},
            {"location":[174.79,-41.27]}]}]}]}]}"""
        val l = Valhalla.lanes(text)
        assertEquals(1, l.size)
        assertEquals(-41.28, l[0].first.lat, 1e-9)
        assertEquals(listOf(null, "right", "right"), l[0].second.map { it.use })
        assertEquals(listOf("straight", "right"), l[0].second[1].dirs)
    }

    @Test fun aGapInGpsThroughAWaypointStillCountsIt() {
        val r = lRoute()
        val nav = Navigator(r)
        for (i in 0..40 step 2) nav.update(at(r, i))
        // next fix 1.2 km on, just round the corner (Corner waypoint at 5 km)
        val s = nav.update(at(r, 52))
        assertFalse(s.offRoute)
        assertTrue(1 in s.reached)
        assertEquals(5200.0, s.progress, 20.0)
    }

    @Test fun passingRightByAWaypointBetweenFixesCountsIt() {
        val r = lRoute()
        val nav = Navigator(r)
        for (i in 0..49) nav.update(at(r, i))
        // one fix 100 m before the corner, the next 300 m after it: the straight line between them cuts the corner
        val s = nav.update(at(r, 53))
        assertTrue(1 in s.reached)
    }

    /** Out 1 km east, 60 m north, then back west: the return leg runs 60 m from the way out. */
    private fun uRoute(): NavRoute {
        val pts = ArrayList<LatLng>()
        val lat0 = -41.0; val lng0 = 175.0
        val dLng = 100.0 / (111_320 * Math.cos(Math.toRadians(lat0)))
        for (i in 0..10) pts.add(LatLng(lat0, lng0 + i * dLng))
        for (i in 10 downTo 0) pts.add(LatLng(lat0 + 60.0 / 111_320, lng0 + i * dLng))
        return NavRoute(
            rideId = "u", rideName = "U", shape = Polyline.encode(pts),
            maneuvers = emptyList(),
            // A on the way out, B on the way back right beside A, then the finish
            stops = listOf(Stop(0, "Start"), Stop(5, "A"), Stop(16, "B"), Stop(21, "Finish")),
            distance = 2120.0, duration = 300.0, builtAt = 0, source = "valhalla",
        )
    }

    @Test fun aWaypointBesideTheOneYouReachDoesNotDisappearWithIt() {
        val r = uRoute()
        val nav = Navigator(r)
        var s = nav.update(at(r, 0))
        for (i in 1..5) s = nav.update(at(r, i))
        assertTrue(1 in s.reached)
        assertFalse("B is 60 m away on the way back, not reached yet", 2 in s.reached)
        for (i in 6..16) s = nav.update(at(r, i))
        assertTrue(2 in s.reached)
    }

    @Test fun theFinishIsOnlyReachedAtTheEnd() {
        val r = lRoute()
        val nav = Navigator(r)
        var s = nav.update(at(r, 0))
        for (i in 1..99) s = nav.update(at(r, i))
        assertFalse("100 m short of the end isn't finished", s.finished)
        s = nav.update(at(r, 100))
        assertTrue(s.finished)
    }

    private fun sample(): NavRoute = Ride.json.decodeFromString(
        NavRoute.serializer(), javaClass.getResource("/wairarapa.json")!!.readText())

    /** Rides the sample route with the simulator at [speedUp] and returns the waypoints reached in order and whether End day came up. */
    private fun rideSample(speedUp: Double): Pair<List<Int>, Boolean> {
        val r = sample()
        val nav = Navigator(r)
        val sim = Simulator(r)   // starts at riding pace, like the app, then speeds up
        val order = ArrayList<Int>()
        var endDay = false
        var t = 0L
        var s = nav.update(sim.step(0))
        while (!s.finished && t < 20_000) {
            if (t == 5L) sim.speedUp = speedUp
            s = nav.update(sim.step(++t * 1000))
            s.reached.sorted().forEach { if (it !in order) order += it }
            if (s.dayEnded != null) endDay = true
        }
        return order to endDay
    }

    @Test fun theSampleRideReachesEveryWaypointInOrderAtRidingPace() {
        val (order, endDay) = rideSample(1.0)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), order)
        assertTrue(endDay)
    }

    @Test fun theSampleRideReachesEveryWaypointWithGapsBetweenFixes() {
        // 10x: about 250 m between fixes, like a GPS dropout
        val (order, endDay) = rideSample(10.0)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), order)
        assertTrue(endDay)
    }
}
