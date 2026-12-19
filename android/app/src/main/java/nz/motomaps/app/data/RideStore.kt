package nz.motomaps.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import nz.motomaps.app.nav.NavRoute
import java.io.File

/** Rides and their offline routes, kept as JSON files on the phone. */
class RideStore(context: Context) {
    private val rideDir = File(context.filesDir, "rides").apply { mkdirs() }
    private val routeDir = File(context.filesDir, "routes").apply { mkdirs() }
    private val json = Ride.json

    private val _rides = MutableStateFlow(load())
    val rides: StateFlow<List<Ride>> = _rides

    /** Goes up each time an offline route is saved or removed. */
    private val _routes = MutableStateFlow(0)
    val routesChanged: StateFlow<Int> = _routes

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")

    private fun load(): List<Ride> = rideDir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { runCatching { json.decodeFromString(Ride.serializer(), it.readText()) }.getOrNull() }
        .sortedByDescending { it.saved }

    fun save(ride: Ride) {
        val f = File(rideDir, safe(ride.id) + ".json")
        val old = if (f.exists()) runCatching { json.decodeFromString(Ride.serializer(), f.readText()) }.getOrNull() else null
        f.writeText(json.encodeToString(Ride.serializer(), ride))
        // A changed plan makes its offline route out of date.
        if (old != null && (old.wps != ride.wps || old.mode != ride.mode || old.line != ride.line)) deleteRoute(ride.id)
        _rides.value = load()
    }

    /** Replaces the cloud rides with a fresh copy, keeping GPX rides. */
    fun replaceCloud(cloud: List<Ride>) {
        val ids = cloud.map { it.id }.toSet()
        _rides.value.filter { it.from == "cloud" && it.id !in ids }.forEach { delete(it.id) }
        cloud.forEach { save(it) }
    }

    /** A two-day ride over the Remutaka Hill to try the app without signing in. */
    fun addSample(): Ride {
        val r = Ride(
            id = "sample-wairarapa",
            name = "Sample: Wairarapa weekend",
            wps = listOf(
                Waypoint(-41.2865, 174.7762, "Wellington"),
                Waypoint(-41.1245, 175.0705, "Upper Hutt"),
                Waypoint(-41.2093, 175.4583, "Featherston", fuel = true),
                Waypoint(-41.2316, 175.5272, "Martinborough", night = true),
                Waypoint(-41.5880, 175.5195, "Cape Palliser road", fuel = false),
                Waypoint(-40.9511, 175.6578, "Masterton"),
            ),
            mode = "twisty",
            saved = System.currentTimeMillis(),
            from = "gpx",
        )
        save(r)
        return r
    }

    fun get(id: String): Ride? = _rides.value.firstOrNull { it.id == id }

    fun delete(id: String) {
        File(rideDir, safe(id) + ".json").delete()
        deleteRoute(id)
        _rides.value = load()
    }

    fun route(id: String): NavRoute? = File(routeDir, safe(id) + ".json").takeIf { it.exists() }?.let {
        runCatching { json.decodeFromString(NavRoute.serializer(), it.readText()) }.getOrNull()
    }

    fun saveRoute(route: NavRoute) {
        File(routeDir, safe(route.rideId) + ".json").writeText(json.encodeToString(NavRoute.serializer(), route))
        _routes.value++
    }

    fun deleteRoute(id: String) {
        if (File(routeDir, safe(id) + ".json").delete()) _routes.value++
    }
}
