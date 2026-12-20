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

/** Where a ride starts from. */
sealed class StartFrom {
    /** Head to the start waypoint first. */
    object Start : StartFrom()
    /** Join the route at the closest point to where you are now. */
    object Here : StartFrom()
    /** Carry on a multi-day ride from the overnight stop that ends day [day] - 1. */
    data class Day(val day: Int) : StartFrom()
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
    /** Off the line, going the wrong way, or past a waypoint you haven't reached. */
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
    /** Positions in route.stops of the waypoints you've reached or skipped. */
    val reached: Set<Int> = emptySet(),
    /** Position in route.stops of the next waypoint you still have to reach. */
    val target: Int? = null,
    /** Straight-line metres and compass bearing to [target]. */
    val distanceToTarget: Double = 0.0,
    val bearingToTarget: Double? = null,
    /** Riding back along the line the way you came. */
    val wrongWay: Boolean = false,
    /** The day that ended at the overnight stop you reached last, while you're still near it. */
    val dayEnded: Int? = null,
    /** next/then come from fresh directions back to the missed waypoint. */
    val viaDetour: Boolean = false,
)

/**
 * Follows a rider along a planned line. It never changes the plan and never
 * skips a waypoint by itself: you only count as further along than the next
 * waypoint once you've reached it, or chosen to skip it.
 */
class Navigator(val route: NavRoute, startFrom: StartFrom = StartFrom.Start) {
    private val pts = route.points
    private val cum = route.cum
    private var seg = -1          // segment index of the last good match
    private var progress = 0.0
    private var maxProgress = 0.0
    private var offCount = 0
    private var offRoute = false
    private val reached = LinkedHashSet<Int>()
    private val startFrom = startFrom
    private var joined = false
    private var lastNight: Int? = null
    private var lastPos: LatLng? = null
    private var lastOnLine = false   // stop position of the overnight stop reached last

    companion object {
        const val ON_ROUTE_M = 40.0
        const val OFF_ROUTE_M = 70.0
        const val OFF_FIXES = 3
        const val LOOK_BACK_M = 150.0
        const val LOOK_AHEAD_M = 3000.0
        const val FINISH_M = 60.0
        /** Close enough to a waypoint to count as reached. */
        const val REACH_M = 60.0
        /** Going back this far along the line counts as the wrong way. */
        const val WRONG_WAY_M = 250.0
    }

    init {
        if (startFrom is StartFrom.Day) {
            var nights = 0
            for (k in 0 until route.stops.size - 1) {
                reached += k
                if (k > 0 && route.stops[k].night) nights++
                if (nights >= startFrom.day - 1) break
            }
            progress = stopAt(reached.last())
            maxProgress = progress
            seg = segAt(progress)
        }
    }

    private fun stopAt(k: Int) = cum[route.stops[k].index.coerceIn(0, cum.size - 1)]

    /** The next waypoint not yet reached or skipped. */
    private fun target(): Int? = route.stops.indices.firstOrNull { it !in reached }

    /** Skips the next waypoint, only ever when you ask. */
    fun skip(): Boolean {
        val t = target() ?: return false
        if (t == route.stops.size - 1) return false   // the finish can't be skipped
        reached += t
        return true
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

    /** Marks waypoints reached: by being close to them, or by riding the line through them. */
    private fun markReached(p: LatLng, onLine: Boolean, tolerance: Double) {
        while (true) {
            val t = target() ?: return
            val stop = route.stops[t]
            val sp = pts[stop.index.coerceIn(0, pts.size - 1)]
            val reach = REACH_M + (tolerance - OFF_ROUTE_M)
            val close = Geo.distance(p, sp) <= reach
            val through = onLine && t > 0 && progress >= stopAt(t) - 15
            // between two fixes (fast, or a gap in GPS) you went right past it
            val prev = lastPos
            val passed = prev != null && Geo.distance(prev, p) <= 2000 && Geo.projectOnSegment(sp, prev, p).second <= reach + 40
            if (!close && !through && !passed) return
            reached += t
            if (t > 0 && t < route.stops.size - 1 && stop.night) lastNight = t
        }
    }

    fun update(fix: Fix): NavState {
        if (pts.size < 2) return NavState(fix = fix)
        val p = fix.pos
        val tolerance = OFF_ROUTE_M + ((fix.accuracy ?: 0.0) - 20.0).coerceIn(0.0, 50.0)

        if (!joined) {
            joined = true
            if (startFrom is StartFrom.Here) {
                // Join wherever the line is closest; waypoints before that point count as done.
                val h = nearest(p, 0, pts.size - 2)!!
                val along = h.along(cum)
                for (k in route.stops.indices) if (k < route.stops.size - 1 && stopAt(k) <= along + 1) reached += k
                if (reached.isEmpty()) reached += 0
                progress = along
                maxProgress = along
                seg = h.seg
            }
        }
        markReached(p, onLine = false, tolerance = tolerance)

        // A gap between fixes (fast riding, a tunnel, lost signal) can carry you through a
        // waypoint between two fixes. If you were on the line and the jump along the line
        // matches the distance you actually moved, you rode through it; a shortcut that
        // skips a detour is much shorter in a straight line, so it doesn't count.
        val prev = lastPos
        if (prev != null && lastOnLine && seg >= 0 && !offRoute) {
            val ahead = nearest(p, seg, segAt(progress + LOOK_AHEAD_M))
            if (ahead != null && ahead.dist <= tolerance) {
                val along = ahead.along(cum) - progress
                val moved = Geo.distance(prev, p)
                if (along > 0 && along <= 2000 && moved >= 0.8 * along) {
                    while (true) {
                        val t = target() ?: break
                        if (t == 0 || stopAt(t) > progress + along) break
                        reached += t
                        if (t < route.stops.size - 1 && route.stops[t].night) lastNight = t
                    }
                }
            }
        }

        // You can't be further along than the next waypoint you haven't reached.
        val t0 = target()
        val gate = if (t0 == null || t0 == 0) (if (t0 == 0) 0.0 else route.length) else stopAt(t0) + 30
        val gateSeg = segAt(gate)
        val window = if (seg < 0) null else
            nearest(p, segAt(progress - LOOK_BACK_M), minOf(segAt(progress + LOOK_AHEAD_M), gateSeg))

        val hit: Hit = when {
            window != null && window.dist <= tolerance -> window
            else -> {
                // Lost or just started: look along the line up to the next waypoint, preferring what is ahead.
                val all = nearest(p, 0, gateSeg)!!
                val ahead = if (seg >= 0) nearest(p, minOf(seg, gateSeg), gateSeg) else null
                if (ahead != null && ahead.dist <= ON_ROUTE_M) ahead else all
            }
        }

        var onLine = false
        if (t0 == 0 && Geo.distance(p, pts[0]) > REACH_M + (tolerance - OFF_ROUTE_M)) {
            // Still heading to the start.
            offCount = 0
            offRoute = true
        } else if (hit.dist <= tolerance) {
            offCount = 0
            if (!(offRoute && hit.dist > ON_ROUTE_M)) offRoute = false   // ease back in properly
            seg = hit.seg
            progress = hit.along(cum)
            onLine = true
        } else {
            offCount++
            if (offCount >= OFF_FIXES || seg < 0) offRoute = true
        }
        lastPos = p
        lastOnLine = onLine
        if (onLine) {
            markReached(p, onLine = true, tolerance = tolerance)
            maxProgress = maxOf(maxProgress, progress)
        }
        val wrongWay = onLine && progress < maxProgress - WRONG_WAY_M
        if (onLine && !wrongWay && progress >= maxProgress - 30) maxProgress = maxOf(maxProgress, progress)
        val off = offRoute || wrongWay

        val snapped = Geo.interpolate(pts[hit.seg], pts[hit.seg + 1], hit.t)
        val total = route.length
        val remaining = (total - progress).coerceAtLeast(0.0)
        val next = route.maneuvers.firstOrNull { cum[it.index.coerceIn(0, cum.size - 1)] > progress + 5 }
        val toNext = next?.let { cum[it.index.coerceIn(0, cum.size - 1)] - progress } ?: remaining
        val then = next?.let { n ->
            route.maneuvers.firstOrNull { it.index > n.index }
                ?.takeIf { cum[it.index.coerceIn(0, cum.size - 1)] - cum[n.index.coerceIn(0, cum.size - 1)] < 300 }
        }
        val target = target()
        val nights = reached.count { it > 0 && it < route.stops.size - 1 && route.stops[it].night }
        val nextStop = target?.takeIf { it > 0 }?.let { route.stops[it] }
        val finished = target == null
        val tPos = target?.let { pts[route.stops[it].index.coerceIn(0, pts.size - 1)] }
        // offered until you press it or reach the next waypoint (the hotel may be a little further on)
        val dayEnded = lastNight?.takeIf { target != null && target == it + 1 }?.let { k ->
            1 + (1 until k).count { route.stops[it].night }
        }
        return NavState(
            fix = fix,
            progress = progress,
            remaining = remaining,
            remainingTime = if (total > 0) route.duration * remaining / total else 0.0,
            snapped = snapped,
            offRoute = off && !finished,
            distanceToLine = hit.dist,
            bearingToLine = if (off) Geo.bearing(p, snapped) else null,
            next = if (off) null else next,
            distanceToNext = toNext,
            then = if (off) null else then,
            nextStop = nextStop,
            distanceToStop = nextStop?.let { (stopAt(target) - progress).coerceAtLeast(0.0) } ?: 0.0,
            day = 1 + nights,
            finished = finished,
            reached = reached.toSet(),
            target = target,
            distanceToTarget = tPos?.let { Geo.distance(p, it) } ?: 0.0,
            bearingToTarget = tPos?.let { Geo.bearing(p, it) },
            wrongWay = wrongWay,
            dayEnded = dayEnded,
        )
    }
}
