package nz.motomaps.app.nav

import kotlin.math.cos
import kotlin.math.sin

/**
 * A pretend bike for trying the app without riding: it moves along the planned
 * line at a riding pace, slowing for turns, and can wander off the route.
 */
class Simulator(private val route: NavRoute) {
    var along = 0.0
        private set
    /** How far to the side of the route the bike is, in metres (0 = on the line). */
    var sideways = 0.0
    var speedUp = 1.0

    private fun pointAt(d: Double): Pair<LatLng, Double> {
        val pts = route.points
        val cum = route.cum
        if (pts.size < 2) return pts.firstOrNull()?.let { it to 0.0 } ?: (LatLng(0.0, 0.0) to 0.0)
        var i = cum.indexOfFirst { it > d } - 1
        if (i < 0) i = pts.size - 2
        i = i.coerceIn(0, pts.size - 2)
        val segLen = (cum[i + 1] - cum[i]).takeIf { it > 0 } ?: 1.0
        val t = ((d - cum[i]) / segLen).coerceIn(0.0, 1.0)
        return Geo.interpolate(pts[i], pts[i + 1], t) to Geo.bearing(pts[i], pts[i + 1])
    }

    /** Riding speed in m/s at a point: slower close to a turn. */
    private fun cruise(d: Double): Double {
        val next = route.maneuvers.firstOrNull { route.cum[it.index.coerceIn(0, route.cum.size - 1)] > d }
        val toTurn = next?.let { route.cum[it.index.coerceIn(0, route.cum.size - 1)] - d } ?: Double.MAX_VALUE
        return when {
            toTurn < 80 -> 9.0     // ~30 km/h through the turn
            toTurn < 300 -> 16.0   // ~60 km/h
            else -> 25.0           // ~90 km/h
        }
    }

    /** Starts the pretend ride [d] metres along the line, e.g. at an overnight stop. */
    fun jumpTo(d: Double) { along = d.coerceIn(0.0, route.length) }

    /** Moves on by one second (times [speedUp]) and returns the new GPS fix. */
    fun step(now: Long): Fix {
        val v = cruise(along)
        along = (along + v * speedUp).coerceAtMost(route.length)
        val (p, brg) = pointAt(along)
        val pos = if (sideways == 0.0) p else {
            val a = Math.toRadians(brg + 90)
            val dLat = sideways * cos(a) / 111_320.0
            val dLng = sideways * sin(a) / (111_320.0 * cos(Math.toRadians(p.lat)))
            LatLng(p.lat + dLat, p.lng + dLng)
        }
        // the speed it's really going, sped up or not, like a real GPS would report
        return Fix(pos.lat, pos.lng, speed = if (along >= route.length) 0.0 else v * speedUp, accuracy = 5.0, bearing = brg, time = now)
    }
}
