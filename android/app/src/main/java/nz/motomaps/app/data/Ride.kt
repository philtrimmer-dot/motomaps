package nz.motomaps.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nz.motomaps.app.nav.LatLng
import nz.motomaps.app.nav.Polyline

/** A via point, in the same shape the MotoMaps website saves it. */
@Serializable
data class Waypoint(
    val lat: Double,
    val lng: Double,
    val name: String? = null,
    val night: Boolean = false,
    val fuel: Boolean = false,
)

/**
 * A planned ride, matching the JSON the website keeps in Firestore at
 * users/{uid}/rides/{id} (field "json"). Unknown fields are ignored.
 */
@Serializable
data class Ride(
    val id: String = "",
    val name: String = "Ride",
    val wps: List<Waypoint> = emptyList(),
    /** fast, short, nohwy or twisty. Null when it came from a GPX file. */
    val mode: String? = null,
    val dist: Double = 0.0,
    val time: Double = 0.0,
    /** Route line, encoded at precision 5 and thinned to about 600 points by the website. */
    val line: String = "",
    val saved: Long = 0,
    /** Full-detail line from a GPX file, encoded at precision 6. Not used by the website. */
    val track: String? = null,
    /** "cloud" or "gpx". */
    val from: String = "cloud",
) {
    fun referenceLine(): List<LatLng> = when {
        !track.isNullOrEmpty() -> Polyline.decode(track, 6)
        line.isNotEmpty() -> Polyline.decode(line, 5)
        else -> emptyList()
    }

    val days: Int get() = 1 + wps.drop(1).dropLast(1).count { it.night }

    companion object {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
        fun fromWebJson(s: String): Ride? = runCatching { json.decodeFromString(serializer(), s) }.getOrNull()
    }
}
