package nz.motomaps.app.nav

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** What a small info box on the riding screen can show. Swipe a box to change it. */
enum class InfoKind(val label: String) {
    NEXT_STOP_KM("next via point"),
    NEXT_STOP_TIME("time to via point"),
    DAY_END_ARRIVAL("arrive day's end"),
    FINISH_KM("to the finish"),
    FINISH_ARRIVAL("arrive at finish"),
}

/** [pin] is the number of the next via point ("1", "2" …) or "flag" for the finish, shown beside the value. */
data class InfoValue(val value: String, val label: String, val pin: String? = null)

object RideInfo {
    /** The next option for a box, skipping the one the other box shows. */
    fun cycle(current: InfoKind, other: InfoKind, step: Int): InfoKind {
        val all = InfoKind.entries
        var i = all.indexOf(current)
        do { i = (i + step + all.size) % all.size } while (all[i] == other)
        return all[i]
    }

    /** Riding time for a stretch of the route, scaled from the planned riding time. */
    fun timeFor(route: NavRoute, metres: Double) =
        if (route.length > 0) route.duration * metres / route.length else 0.0

    private fun at(route: NavRoute, stop: Stop) = route.cum[stop.index.coerceIn(0, route.cum.size - 1)]

    /** Tonight's stop: the next overnight stop ahead, or the finish on the last day. */
    fun dayEnd(route: NavRoute, progress: Double): Stop? =
        route.stops.drop(1).dropLast(1).firstOrNull { it.night && at(route, it) > progress + 30 } ?: route.stops.lastOrNull()

    /** Tonight's stop counted from the next waypoint you still have to reach, so it never skips ahead. */
    fun dayEndFrom(route: NavRoute, target: Int): Int =
        (maxOf(target, 1) until route.stops.size - 1).firstOrNull { route.stops[it].night } ?: (route.stops.size - 1)

    /** The pin beside "next via point": its number, or a flag once the next one is the finish. */
    fun pin(route: NavRoute, s: NavState): String? = s.target?.let { if (it >= route.stops.size - 1) "flag" else if (it == 0) null else "$it" }

    fun clock(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH).withZone(zone).format(Instant.ofEpochMilli(epochMs)).lowercase()

    fun hm(seconds: Double): String {
        val min = (seconds / 60).roundToInt()
        return if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
    }

    fun km(m: Double): String = when {
        m < 1000 -> "${((m / 10).roundToInt() * 10)} m"
        m < 10_000 -> String.format(Locale.ENGLISH, "%.1f km", m / 1000)
        else -> "${(m / 1000).roundToInt()} km"
    }

    fun value(kind: InfoKind, route: NavRoute, s: NavState, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): InfoValue {
        return when (kind) {
            // short fixed labels read faster at a glance than place names
            InfoKind.NEXT_STOP_KM -> InfoValue(km(s.distanceToStop), kind.label, pin(route, s))
            InfoKind.NEXT_STOP_TIME -> InfoValue(hm(timeFor(route, s.distanceToStop)), kind.label, pin(route, s))
            InfoKind.DAY_END_ARRIVAL -> {
                val d = s.target?.takeIf { route.stops.size > 1 }?.let { t ->
                    // to the next waypoint, then along the plan to tonight's stop
                    val end = dayEndFrom(route, t)
                    s.distanceToStop.takeIf { t > 0 }.let { it ?: 0.0 } +
                        (at(route, route.stops[end]) - at(route, route.stops[maxOf(t, 0)])).coerceAtLeast(0.0)
                } ?: s.remaining
                InfoValue(clock(nowMs + (timeFor(route, d) * 1000).toLong(), zone), kind.label)
            }
            InfoKind.FINISH_KM -> InfoValue(km(s.remaining), kind.label)
            InfoKind.FINISH_ARRIVAL -> InfoValue(clock(nowMs + (s.remainingTime * 1000).toLong(), zone), kind.label)
        }
    }
}
