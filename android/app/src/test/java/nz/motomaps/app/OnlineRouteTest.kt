package nz.motomaps.app

import kotlinx.coroutines.runBlocking
import nz.motomaps.app.data.Ride
import nz.motomaps.app.data.RouteBuilder
import nz.motomaps.app.data.Valhalla
import nz.motomaps.app.data.Waypoint
import nz.motomaps.app.nav.Polyline
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Talks to the real route server, so it only runs when ONLINE_TESTS=1
 * (the "online-check" job on GitHub).
 */
class OnlineRouteTest {
    private fun online() = assumeTrue(System.getenv("ONLINE_TESTS") == "1")

    private val loop = listOf(
        Waypoint(-41.2865, 174.7762, "Wellington"),
        Waypoint(-41.2093, 175.4583, "Featherston"),
        Waypoint(-41.2316, 175.5272, "Martinborough"),
        Waypoint(-41.5880, 175.5195, "Cape Palliser road"),
        Waypoint(-40.9511, 175.6578, "Masterton"),
    )

    @Test fun plannedRideGetsTurnByTurn() = runBlocking {
        online()
        val ride = Ride("p", "Planned", loop, mode = "twisty")
        val r = RouteBuilder.build(ride)
        assertEquals("valhalla", r.source)
        assertTrue(r.maneuvers.size > 10)
        assertTrue(r.maneuvers.all { it.text.isNotBlank() })
        assertEquals(5, r.stops.size)
    }

    @Test fun plannedRideWithManyPointsIsSplit() = runBlocking {
        online()
        Thread.sleep(1500)
        val many = (0..11).map { i ->
            val a = loop[minOf(i / 3, loop.size - 2)]
            val b = loop[minOf(i / 3, loop.size - 2) + 1]
            val t = (i % 3) / 3.0
            Waypoint(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t, "P$i")
        }
        val r = RouteBuilder.routeVia(Ride("m", "Many", many, mode = "fast"), "fast")
        println("many: stops=${r.stops.map { it.index }} turns=${r.maneuvers.size} km=${r.distance / 1000}")
        assertEquals(12, r.stops.size)
        assertEquals(r.stops.map { it.index }.sorted(), r.stops.map { it.index })
        assertEquals(12, r.stops.map { it.index }.toSet().size)
        assertEquals(r.points.size - 1, r.stops.last().index)
    }

    @Test fun recordedTrackOnlyGetsDirectionsAlongIt() = runBlocking {
        online()
        // Pretend someone recorded this loop on another app: only a track, start and finish.
        val track = Valhalla.parseTrip(Valhalla.post(Valhalla.request(loop, "twisty"))).points
        Thread.sleep(1100)
        val ride = Ride(
            "t", "Recorded", listOf(Waypoint(track.first().lat, track.first().lng, "Start"), Waypoint(track.last().lat, track.last().lng, "Finish")),
            track = Polyline.encode(track, 6), from = "gpx",
        )
        val r = RouteBuilder.build(ride) { println(it) }
        println("source=${r.source} mode=${r.mode} match=${r.match} turns=${r.maneuvers.size} km=${r.distance / 1000}")
        assertEquals("valhalla", r.source)
        assertTrue("match ${r.match}", r.match >= RouteBuilder.ALONG_MATCH)
        assertTrue(r.maneuvers.isNotEmpty())
    }

    /** How much lane information the route server has for NZ roads (OSRM-style answer). */
    @Test fun laneInfoAvailable() {
        online()
        val trips = listOf(
            "Wellington CBD to Petone" to listOf(Waypoint(-41.2790, 174.7790), Waypoint(-41.2260, 174.8800)),
            "Auckland CBD to Takapuna" to listOf(Waypoint(-36.8485, 174.7633), Waypoint(-36.7880, 174.7720)),
            "Christchurch to airport" to listOf(Waypoint(-43.5321, 172.6362), Waypoint(-43.4890, 172.5370)),
        )
        for ((name, wps) in trips) {
            Thread.sleep(1500)
            val body = Valhalla.request(wps, "fast").let {
                val o = kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject.toMutableMap()
                o["format"] = kotlinx.serialization.json.JsonPrimitive("osrm")
                o["banner_instructions"] = kotlinx.serialization.json.JsonPrimitive(true)
                kotlinx.serialization.json.JsonObject(o).toString()
            }
            val text = runCatching { Valhalla.post(body) }.getOrElse { println("$name: ${it.message}"); continue }
            val root = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject
            val steps = root["routes"]!!.jsonArray[0].jsonObject["legs"]!!.jsonArray[0].jsonObject["steps"]!!.jsonArray
            var withLanes = 0; var turns = 0; var example = ""
            for (st in steps) {
                val m = st.jsonObject["maneuver"]!!.jsonObject
                if (m["type"]?.jsonPrimitive?.content in setOf("turn", "fork", "off ramp", "end of road", "merge", "on ramp")) turns++
                val lanes = st.jsonObject["intersections"]?.jsonArray?.mapNotNull { it.jsonObject["lanes"] }.orEmpty()
                if (lanes.isNotEmpty()) { withLanes++; if (example.isEmpty()) example = lanes.first().toString().take(300) }
            }
            println("$name: ${steps.size} steps, $turns turns, $withLanes with lane info. e.g. $example")
        }
    }
}
