package nz.motomaps.app.nav

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** One turn instruction, attached to a point index on the route line. */
@Serializable
data class Maneuver(
    val index: Int,
    /** Valhalla maneuver type (see https://valhalla.github.io/valhalla/api/turn-by-turn/api-reference/). */
    val type: Int,
    val text: String,
    /** Spoken just before the turn, e.g. "Turn left onto Main Street." */
    val verbalPre: String? = null,
    /** Spoken as an early warning, e.g. "Turn left onto Main Street." */
    val verbalAlert: String? = null,
    val street: String? = null,
    /** For entering a roundabout: which exit to take. */
    val exitCount: Int? = null,
    /** The lanes at this junction, left to right, when the map has them. */
    val lanes: List<Lane>? = null,
)

/** One lane: its arrows (left, slight right, straight…) and, if it's a lane to use, which of them. */
@Serializable
data class Lane(val dirs: List<String>, val use: String? = null)

/** A planned via point, attached to a point index on the route line. */
@Serializable
data class Stop(
    val index: Int,
    val name: String,
    val night: Boolean = false,
    val fuel: Boolean = false,
)

/**
 * Everything needed to follow a ride with no signal: the full line,
 * the turn instructions and the via points. Saved as JSON on the phone.
 */
@Serializable
data class NavRoute(
    val rideId: String,
    val rideName: String,
    /** Encoded at precision 6. */
    val shape: String,
    val maneuvers: List<Maneuver>,
    val stops: List<Stop>,
    val distance: Double,
    val duration: Double,
    val builtAt: Long,
    /** "valhalla" (with turn instructions) or "line" (follow the line only). */
    val source: String,
    /** Which route style matched, for GPX rides. */
    val mode: String? = null,
    /** Share of the planned line this route covers, 0..1. */
    val match: Double = 1.0,
) {
    @Transient
    val points: List<LatLng> = Polyline.decode(shape, 6)

    /** Distance from the start to each point, in metres. */
    @Transient
    val cum: DoubleArray = DoubleArray(points.size).also {
        for (i in 1 until points.size) it[i] = it[i - 1] + Geo.distance(points[i - 1], points[i])
    }

    val length: Double get() = if (cum.isEmpty()) 0.0 else cum.last()

    /** The point [d] metres from the start. */
    fun pointAt(d: Double): LatLng {
        if (points.size < 2) return points.firstOrNull() ?: LatLng(0.0, 0.0)
        val x = d.coerceIn(0.0, length)
        var lo = 0
        var hi = cum.size - 1
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (cum[mid] <= x) lo = mid else hi = mid - 1 }
        val i = lo.coerceAtMost(points.size - 2)
        val seg = cum[i + 1] - cum[i]
        return Geo.interpolate(points[i], points[i + 1], if (seg > 0) (x - cum[i]) / seg else 0.0)
    }

    /**
     * How sharply the road turns at a maneuver, from the line itself: degrees,
     * negative to the left, positive to the right. For a roundabout it is the
     * direction you leave it compared with the direction you came in.
     */
    fun turnAngle(m: Maneuver): Double {
        val i = m.index.coerceIn(0, points.size - 1)
        val outIdx = if (m.type == 26) maneuvers.firstOrNull { it.index > m.index && it.type == 27 }?.index ?: i else i
        val inA = pointAt(cum[i] - 30)
        val inB = points[i]
        val outA = points[outIdx.coerceIn(0, points.size - 1)]
        val outB = pointAt(cum[outIdx.coerceIn(0, points.size - 1)] + 30)
        if (inA == inB || outA == outB) return 0.0
        val d = Geo.bearing(outA, outB) - Geo.bearing(inA, inB)
        return ((d + 540) % 360) - 180
    }
    val hasTurns: Boolean get() = maneuvers.isNotEmpty()
}
