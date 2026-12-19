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
)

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
    val hasTurns: Boolean get() = maneuvers.isNotEmpty()
}
