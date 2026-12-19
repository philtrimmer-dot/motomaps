package nz.motomaps.app.data

import kotlinx.coroutines.delay
import nz.motomaps.app.nav.*

/**
 * Builds the offline route for a ride. It asks the route server for turn
 * instructions, then checks the answer follows the planned line. If it doesn't,
 * the app follows the planned line itself, without turn instructions.
 */
object RouteBuilder {
    const val GOOD_MATCH = 0.95
    const val MATCH_M = 60.0

    /** Share of the reference line's points that lie within MATCH_M of the route. */
    fun match(reference: List<LatLng>, route: List<LatLng>): Double {
        if (reference.isEmpty()) return 1.0
        if (route.size < 2) return 0.0
        // Thin the reference to about one point per 200 m so long rides stay quick.
        val ref = ArrayList<LatLng>()
        var last: LatLng? = null
        for (p in reference) if (last == null || Geo.distance(last, p) >= 200) { ref.add(p); last = p }
        var hits = 0
        for (p in ref) {
            var best = Double.MAX_VALUE
            for (i in 0 until route.size - 1) {
                val a = route[i]
                // cheap reject: skip segments clearly far away (0.05 degrees is about 5 km)
                if (Math.abs(a.lat - p.lat) > 0.05 && Math.abs(route[i + 1].lat - p.lat) > 0.05) continue
                val d = Geo.projectOnSegment(p, a, route[i + 1]).second
                if (d < best) { best = d; if (d < MATCH_M) break }
            }
            if (best <= MATCH_M) hits++
        }
        return hits.toDouble() / ref.size
    }

    /** A route that just follows the planned line, with the via points placed on it. */
    fun lineOnly(ride: Ride, line: List<LatLng>): NavRoute {
        val stops = ride.wps.mapIndexed { i, w ->
            val p = LatLng(w.lat, w.lng)
            var bi = 0
            var bd = Double.MAX_VALUE
            for (j in line.indices) {
                val d = Geo.distance(p, line[j]); if (d < bd) { bd = d; bi = j }
            }
            Stop(bi, w.name ?: "Point ${i + 1}", w.night, w.fuel)
        }.let { s ->
            // keep them in order along the line
            var prev = 0
            s.map { st -> val idx = maxOf(prev, st.index); prev = idx; st.copy(index = idx) }
        }
        val length = line.zipWithNext { a, b -> Geo.distance(a, b) }.sum()
        return NavRoute(
            rideId = ride.id, rideName = ride.name,
            shape = Polyline.encode(line, 6), maneuvers = emptyList(), stops = stops,
            distance = length, duration = if (ride.time > 0) ride.time else length / (70 / 3.6),
            builtAt = System.currentTimeMillis(), source = "line", mode = ride.mode,
        )
    }

    suspend fun build(ride: Ride, progress: (String) -> Unit = {}): NavRoute {
        val reference = ride.referenceLine()
        val modes = ride.mode?.let { listOf(it) } ?: listOf("twisty", "nohwy", "fast", "short")
        var best: NavRoute? = null
        var lastError: Exception? = null
        if (ride.wps.size >= 2) {
            for ((n, mode) in modes.withIndex()) {
                if (n > 0) delay(1100) // the public route server asks for at most one request a second
                progress(if (modes.size > 1) "Matching route style ${n + 1} of ${modes.size}…" else "Getting turn-by-turn directions…")
                try {
                    val r = Valhalla.parse(Valhalla.post(Valhalla.request(ride.wps, mode)), ride, mode)
                    val m = match(reference, r.points)
                    val scored = r.copy(match = m)
                    if (best == null || m > best.match) best = scored
                    if (m >= GOOD_MATCH) break
                } catch (e: Exception) {
                    lastError = e
                }
            }
        }
        best?.let { if (it.match >= GOOD_MATCH || reference.size < 2) return it }
        if (reference.size >= 2) return lineOnly(ride, reference).copy(match = best?.match ?: 0.0)
        throw lastError ?: IllegalStateException("This ride has no route to follow")
    }
}
