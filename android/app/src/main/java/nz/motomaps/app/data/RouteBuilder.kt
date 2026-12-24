package nz.motomaps.app.data

import kotlinx.coroutines.delay
import nz.motomaps.app.nav.Lane
import nz.motomaps.app.nav.*

/**
 * Builds the offline route for a ride. It asks the route server for turn
 * instructions, then checks the answer follows the planned line. If it doesn't,
 * the app follows the planned line itself, without turn instructions.
 */
object RouteBuilder {
    /** The public route server asks for at most one request a second; the phone's own road data doesn't. */
    private suspend fun pause() { if (OfflineRouting.installed() == null) kotlinx.coroutines.delay(1100) }

    const val GOOD_MATCH = 0.95
    const val ALONG_MATCH = 0.9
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

    /** Points every [step] metres along a line, with the direction of travel at each. */
    fun sampleAlong(line: List<LatLng>, step: Double): Pair<List<LatLng>, List<Double>> {
        val pts = ArrayList<LatLng>()
        val hdg = ArrayList<Double>()
        if (line.size < 2) return pts to hdg
        var since = 0.0
        pts.add(line[0]); hdg.add(Geo.bearing(line[0], line[1]))
        for (i in 1 until line.size) {
            since += Geo.distance(line[i - 1], line[i])
            if (since >= step && i < line.size - 1) {
                pts.add(line[i]); hdg.add(Geo.bearing(line[i - 1], line[i + 1])); since = 0.0
            }
        }
        pts.add(line.last()); hdg.add(Geo.bearing(line[line.size - 2], line.last()))
        return pts to hdg
    }

    /** The public route server takes at most 10 points per request. */
    const val CHUNK = 10

    /**
     * Turn-by-turn directions that follow the ride's own line, asked for in pieces
     * of up to CHUNK points, then joined.
     */
    suspend fun followLine(ride: Ride, line: List<LatLng>, progress: (String) -> Unit): NavRoute {
        val (pts, hdg) = sampleAlong(line, 3000.0)
        val points = ArrayList<LatLng>()
        val maneuvers = ArrayList<Maneuver>()
        var length = 0.0
        var time = 0.0
        val starts = (0 until pts.size - 1 step CHUNK - 1).toList()
        for ((n, from) in starts.withIndex()) {
            val to = minOf(from + CHUNK - 1, pts.size - 1)
            progress("Getting turn-by-turn directions along your line… ${n + 1} of ${starts.size}")
            pause()
            val text = try {
                Valhalla.post(Valhalla.requestAlong(pts.subList(from, to + 1), hdg.subList(from, to + 1)))
            } catch (e: Exception) {
                // A busy server, or a point it couldn't match in that direction: wait, then try without directions.
                delay(2500)
                Valhalla.post(Valhalla.requestAlong(pts.subList(from, to + 1), hdg.subList(from, to + 1), strict = false))
            }
            val t = Valhalla.parseTrip(text)
            val offset = if (points.isEmpty()) 0 else points.size - 1
            if (points.isEmpty()) points.addAll(t.points) else points.addAll(t.points.drop(1))
            val lastChunk = to == pts.size - 1
            t.maneuvers.filter { lastChunk || it.type !in 4..6 }.forEach { maneuvers.add(it.copy(index = it.index + offset)) }
            length += t.length
            time += t.time
        }
        // Place the ride's via points on the joined route, in order.
        var prev = 0
        val stops = ride.wps.mapIndexed { i, w ->
            val p = LatLng(w.lat, w.lng)
            var bi = prev
            var bd = Double.MAX_VALUE
            for (j in prev until points.size) {
                val d = Geo.distance(p, points[j]); if (d < bd) { bd = d; bi = j }
            }
            if (i == ride.wps.size - 1) bi = maxOf(bi, points.size - 1).coerceAtMost(points.size - 1)
            prev = bi
            Stop(bi, w.name ?: "Point ${i + 1}", w.night, w.fuel)
        }
        return NavRoute(
            rideId = ride.id, rideName = ride.name, shape = Polyline.encode(points, 6),
            maneuvers = maneuvers, stops = stops, distance = length, duration = time,
            builtAt = System.currentTimeMillis(), source = "valhalla", mode = "line",
        )
    }

    /** The route through the ride's via points in one style, in pieces when there are more than CHUNK. */
    suspend fun routeVia(ride: Ride, mode: String): NavRoute {
        if (ride.wps.size <= CHUNK) return Valhalla.parse(Valhalla.post(Valhalla.request(ride.wps, mode)), ride, mode)
        val points = ArrayList<LatLng>()
        val maneuvers = ArrayList<Maneuver>()
        val legStart = ArrayList<Int>()
        var length = 0.0
        var time = 0.0
        val starts = (0 until ride.wps.size - 1 step CHUNK - 1).toList()
        for ((n, from) in starts.withIndex()) {
            val to = minOf(from + CHUNK - 1, ride.wps.size - 1)
            if (n > 0) pause()
            val t = Valhalla.parseTrip(Valhalla.post(Valhalla.request(ride.wps.subList(from, to + 1), mode)))
            val offset = if (points.isEmpty()) 0 else points.size - 1
            if (points.isEmpty()) points.addAll(t.points) else points.addAll(t.points.drop(1))
            val lastChunk = to == ride.wps.size - 1
            t.maneuvers.filter { lastChunk || it.type !in 4..6 }.forEach { maneuvers.add(it.copy(index = it.index + offset)) }
            // where each via point of this piece starts (its last point starts the next piece)
            t.legStart.dropLast(1).forEach { legStart.add(it + offset) }
            length += t.length
            time += t.time
        }
        legStart.add(points.size - 1)
        val stops = ride.wps.mapIndexed { i, w ->
            Stop(legStart.getOrElse(i) { points.size - 1 }, w.name ?: "Point ${i + 1}", w.night, w.fuel)
        }
        return NavRoute(
            rideId = ride.id, rideName = ride.name, shape = Polyline.encode(points, 6),
            maneuvers = maneuvers, stops = stops, distance = length, duration = time,
            builtAt = System.currentTimeMillis(), source = "valhalla", mode = mode,
        )
    }

    suspend fun build(ride: Ride, progress: (String) -> Unit = {}): NavRoute {
        val r = buildRoute(ride, progress)
        if (r.source != "valhalla" || r.maneuvers.isEmpty()) return r
        return try { addLanes(r, progress) } catch (e: Exception) { r }
    }

    /**
     * Lane arrows: the route server only gives lanes in its OSRM-style answer, so
     * ask again along the chosen route (through points every 3 km, in the
     * direction of travel) and attach each junction's lanes to our turn there.
     */
    suspend fun addLanes(route: NavRoute, progress: (String) -> Unit = {}): NavRoute {
        val (pts, hdg) = sampleAlong(route.points, 3000.0)
        if (pts.size < 2) return route
        val found = ArrayList<Pair<LatLng, List<Lane>>>()
        val starts = (0 until pts.size - 1 step CHUNK - 1).toList()
        for ((n, from) in starts.withIndex()) {
            val to = minOf(from + CHUNK - 1, pts.size - 1)
            progress("Adding lane arrows… ${n + 1} of ${starts.size}")
            pause()
            runCatching {
                found += Valhalla.lanes(Valhalla.post(Valhalla.osrm(Valhalla.requestAlong(pts.subList(from, to + 1), hdg.subList(from, to + 1), strict = false))))
            }
        }
        if (found.isEmpty()) return route
        val withLanes = route.maneuvers.map { m ->
            val at = route.points[m.index.coerceIn(0, route.points.size - 1)]
            val hit = found.minByOrNull { Geo.distance(it.first, at) }?.takeIf { Geo.distance(it.first, at) <= 25 }
            if (hit != null && hit.second.size > 1) m.copy(lanes = hit.second) else m
        }
        return route.copy(maneuvers = withLanes)
    }

    private suspend fun buildRoute(ride: Ride, progress: (String) -> Unit): NavRoute {
        val reference = ride.referenceLine()
        val modes = ride.mode?.let { listOf(it) } ?: listOf("twisty", "nohwy", "fast", "short")
        var best: NavRoute? = null
        var lastError: Exception? = null
        if (ride.wps.size >= 2) {
            for ((n, mode) in modes.withIndex()) {
                if (n > 0) pause() // the public route server asks for at most one request a second
                progress(if (modes.size > 1) "Matching route style ${n + 1} of ${modes.size}…" else "Getting turn-by-turn directions…")
                try {
                    val r = routeVia(ride, mode)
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
        if (reference.size >= 2) {
            // The route styles didn't reproduce the line (for example a ride recorded on
            // another app), so ask for directions along the line itself.
            try {
                val along = followLine(ride, reference, progress)
                val m = match(reference, along.points)
                if (m >= ALONG_MATCH) return along.copy(match = m)
                if (best == null || m > best.match) best = along.copy(match = m)
            } catch (e: Exception) {
                lastError = e
                progress("Couldn't get directions along the line: ${e.message}")
            }
            return lineOnly(ride, reference).copy(match = best?.match ?: 0.0)
        }
        throw lastError ?: IllegalStateException("This ride has no route to follow")
    }
}
