package nz.motomaps.app.nav

/** A GPS fix. Speed in m/s, accuracy in metres. */
data class Fix(
    val lat: Double,
    val lng: Double,
    val speed: Double? = null,
    val accuracy: Double? = null,
    val altitude: Double? = null,
    val bearing: Double? = null,
    val time: Long = 0,
) {
    val pos get() = LatLng(lat, lng)
}

/** What the ride screen shows after each fix. */
data class NavState(
    val fix: Fix? = null,
    /** Metres travelled along the planned line. */
    val progress: Double = 0.0,
    val remaining: Double = 0.0,
    /** Seconds, scaled from the planned riding time. */
    val remainingTime: Double = 0.0,
    /** The closest point on the planned line. */
    val snapped: LatLng? = null,
    val offRoute: Boolean = false,
    /** Metres to the planned line. */
    val distanceToLine: Double = 0.0,
    /** Compass bearing to the closest point of the line, when off route. */
    val bearingToLine: Double? = null,
    val next: Maneuver? = null,
    val distanceToNext: Double = 0.0,
    /** The instruction after the next one, when it comes soon after. */
    val then: Maneuver? = null,
    val nextStop: Stop? = null,
    val distanceToStop: Double = 0.0,
    val day: Int = 1,
    val finished: Boolean = false,
)

/**
 * Follows a rider along a planned line. It never changes the plan: when the
 * rider leaves the line it says so and points back to it.
 */
class Navigator(val route: NavRoute) {
    private val pts = route.points
    private val cum = route.cum
    private var seg = -1          // segment index of the last good match
    private var progress = 0.0
    private var offCount = 0
    private var offRoute = false

    companion object {
        const val ON_ROUTE_M = 40.0
        const val OFF_ROUTE_M = 70.0
        const val OFF_FIXES = 3
        const val LOOK_BACK_M = 150.0
        const val LOOK_AHEAD_M = 3000.0
        const val FINISH_M = 60.0
    }

    private data class Hit(val seg: Int, val t: Double, val dist: Double) {
        fun along(cum: DoubleArray) = cum[seg] + t * (cum[seg + 1] - cum[seg])
    }

    private fun nearest(p: LatLng, from: Int, to: Int): Hit? {
        var best: Hit? = null
        for (i in from.coerceAtLeast(0)..to.coerceAtMost(pts.size - 2)) {
            val (t, d) = Geo.projectOnSegment(p, pts[i], pts[i + 1])
            if (best == null || d < best.dist) best = Hit(i, t, d)
        }
        return best
    }

    private fun segAt(distance: Double): Int {
        var lo = 0
        var hi = cum.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (cum[mid] <= distance) lo = mid else hi = mid - 1
        }
        return lo.coerceAtMost(pts.size - 2)
    }

    fun update(fix: Fix): NavState {
        if (pts.size < 2) return NavState(fix = fix)
        val p = fix.pos
        val window = if (seg < 0) null else
            nearest(p, segAt(progress - LOOK_BACK_M), segAt(progress + LOOK_AHEAD_M))

        val tolerance = OFF_ROUTE_M + ((fix.accuracy ?: 0.0) - 20.0).coerceIn(0.0, 50.0)
        val hit: Hit = when {
            window != null && window.dist <= tolerance -> window
            else -> {
                // Lost or just started: look along the whole line, preferring what is ahead of us.
                val all = nearest(p, 0, pts.size - 2)!!
                val ahead = if (seg >= 0) nearest(p, seg, pts.size - 2) else null
                if (ahead != null && ahead.dist <= ON_ROUTE_M) ahead else all
            }
        }

        if (hit.dist <= tolerance) {
            offCount = 0
            if (offRoute && hit.dist > ON_ROUTE_M) {
                // still easing back in; keep the off-route warning until properly on the line
            } else {
                offRoute = false
            }
            seg = hit.seg
            progress = hit.along(cum)
        } else {
            offCount++
            if (offCount >= OFF_FIXES || seg < 0) offRoute = true
        }

        val snapped = Geo.interpolate(pts[hit.seg], pts[hit.seg + 1], hit.t)
        val total = route.length
        val remaining = (total - progress).coerceAtLeast(0.0)
        val next = route.maneuvers.firstOrNull { cum[it.index.coerceIn(0, cum.size - 1)] > progress + 5 }
        val toNext = next?.let { cum[it.index.coerceIn(0, cum.size - 1)] - progress } ?: remaining
        val then = next?.let { n ->
            route.maneuvers.firstOrNull { it.index > n.index }
                ?.takeIf { cum[it.index.coerceIn(0, cum.size - 1)] - cum[n.index.coerceIn(0, cum.size - 1)] < 300 }
        }
        val passedNights = route.stops.dropLast(1).drop(1).count { it.night && cum[it.index.coerceIn(0, cum.size - 1)] <= progress + 30 }
        val nextStop = route.stops.drop(1).firstOrNull { cum[it.index.coerceIn(0, cum.size - 1)] > progress + 30 }
        val finished = remaining < FINISH_M && !offRoute
        return NavState(
            fix = fix,
            progress = progress,
            remaining = remaining,
            remainingTime = if (total > 0) route.duration * remaining / total else 0.0,
            snapped = snapped,
            offRoute = offRoute,
            distanceToLine = hit.dist,
            bearingToLine = if (offRoute) Geo.bearing(p, snapped) else null,
            next = if (offRoute) null else next,
            distanceToNext = toNext,
            then = if (offRoute) null else then,
            nextStop = nextStop,
            distanceToStop = nextStop?.let { cum[it.index.coerceIn(0, cum.size - 1)] - progress } ?: 0.0,
            day = 1 + passedNights,
            finished = finished,
        )
    }
}
