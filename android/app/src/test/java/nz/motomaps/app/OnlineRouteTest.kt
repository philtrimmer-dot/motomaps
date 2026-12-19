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
}
