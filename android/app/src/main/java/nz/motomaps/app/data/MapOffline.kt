package nz.motomaps.app.data

import android.content.Context
import com.mapbox.bindgen.Value
import com.mapbox.common.TileRegionLoadOptions
import com.mapbox.common.TileStore
import com.mapbox.geojson.MultiPolygon
import com.mapbox.geojson.Point
import com.mapbox.geojson.Polygon
import com.mapbox.maps.GlyphsRasterizationMode
import com.mapbox.maps.OfflineManager
import com.mapbox.maps.Style
import com.mapbox.maps.StylePackLoadOptions
import com.mapbox.maps.TilesetDescriptorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import nz.motomaps.app.nav.Geo
import nz.motomaps.app.nav.LatLng
import nz.motomaps.app.nav.NavRoute
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.cos

/**
 * Saves the Mapbox Streets map on the phone: a low-detail map of all of New Zealand,
 * plus full detail in a band along each ride you get ready.
 */
class MapOffline(private val context: Context) {
    companion object {
        const val STYLE = Style.MAPBOX_STREETS
        const val OVERVIEW = "nz-overview"
        /** How far either side of the route to keep full detail, in metres. */
        const val BAND_M = 2500.0
        /** Most detailed zoom saved along a ride (see saveRide). */
        const val MAX_ZOOM: Byte = 14
        fun regionId(rideId: String) = "ride-" + rideId.replace(Regex("[^A-Za-z0-9_-]"), "_")
    }

    private val prefs = context.getSharedPreferences("offline-map", Context.MODE_PRIVATE)
    private val tileStore by lazy { TileStore.create() }
    private val offline by lazy { OfflineManager() }

    fun hasRide(rideId: String) = prefs.getBoolean(regionId(rideId), false)

    private suspend fun loadStylePack(progress: (Double) -> Unit) = suspendCancellableCoroutine { cont ->
        val c = offline.loadStylePack(
            STYLE,
            StylePackLoadOptions.Builder()
                .glyphsRasterizationMode(GlyphsRasterizationMode.IDEOGRAPHS_RASTERIZED_LOCALLY)
                .acceptExpired(true)
                .build(),
            { p -> if (p.requiredResourceCount > 0) progress(p.completedResourceCount.toDouble() / p.requiredResourceCount) },
            { r ->
                if (r.isValue) cont.resume(Unit)
                else cont.resumeWithException(IllegalStateException(r.error?.message ?: "map style download failed"))
            },
        )
        cont.invokeOnCancellation { c.cancel() }
    }

    private suspend fun loadRegion(
        id: String, geometry: com.mapbox.geojson.Geometry, minZoom: Byte, maxZoom: Byte, progress: (Double) -> Unit,
    ) = suspendCancellableCoroutine { cont ->
        val descriptor = offline.createTilesetDescriptor(
            TilesetDescriptorOptions.Builder()
                .styleURI(STYLE)
                .pixelRatio(context.resources.displayMetrics.density)
                .minZoom(minZoom)
                .maxZoom(maxZoom)
                .build()
        )
        val c = tileStore.loadTileRegion(
            id,
            TileRegionLoadOptions.Builder()
                .geometry(geometry)
                .descriptors(listOf(descriptor))
                .metadata(Value(id))
                .acceptExpired(true)
                .build(),
            { p -> if (p.requiredResourceCount > 0) progress(p.completedResourceCount.toDouble() / p.requiredResourceCount) },
            { r ->
                if (r.isValue) cont.resume(Unit)
                else cont.resumeWithException(IllegalStateException(r.error?.message ?: "map download failed"))
            },
        )
        cont.invokeOnCancellation { c.cancel() }
    }

    /** A band of overlapping boxes along the route, about BAND_M either side. */
    fun band(route: NavRoute): MultiPolygon {
        val boxes = ArrayList<Polygon>()
        var last: LatLng? = null
        val pts = route.points
        for ((i, p) in pts.withIndex()) {
            if (last != null && i < pts.size - 1 && Geo.distance(last, p) < BAND_M) continue
            last = p
            val dLat = BAND_M / 111_320.0
            val dLng = BAND_M / (111_320.0 * cos(Math.toRadians(p.lat)))
            boxes.add(Polygon.fromLngLats(listOf(listOf(
                Point.fromLngLat(p.lng - dLng, p.lat - dLat), Point.fromLngLat(p.lng + dLng, p.lat - dLat),
                Point.fromLngLat(p.lng + dLng, p.lat + dLat), Point.fromLngLat(p.lng - dLng, p.lat + dLat),
                Point.fromLngLat(p.lng - dLng, p.lat - dLat),
            ))))
        }
        return MultiPolygon.fromPolygons(boxes)
    }

    /** Downloads everything needed to see the map along this ride with no signal. */
    /** Saves the map for this ride; returns the region ids of older rides whose maps were removed to make room. */
    suspend fun saveRide(route: NavRoute, progress: (String) -> Unit): List<String> {
        progress("Saving the map style…")
        loadStylePack { }
        if (!prefs.getBoolean(OVERVIEW, false)) {
            val nz = Polygon.fromLngLats(listOf(listOf(
                Point.fromLngLat(165.8, -47.4), Point.fromLngLat(178.9, -47.4),
                Point.fromLngLat(178.9, -34.1), Point.fromLngLat(165.8, -34.1), Point.fromLngLat(165.8, -47.4),
            )))
            loadRegion(OVERVIEW, nz, 0, 10) { f -> progress("Saving the map of New Zealand… ${(f * 100).toInt()}%") }
            prefs.edit().putBoolean(OVERVIEW, true).apply()
        }
        // Mapbox lets an app keep at most 750 "tile packs" offline in total. Zoom 11-14 uses one pack
        // per ~15 km square (zoom 15-16 would need about four times as many), so long rides fit.
        // If it still doesn't fit, the maps of the rides saved longest ago are removed to make room.
        val id = regionId(route.rideId)
        val removed = ArrayList<String>()
        while (true) {
            try {
                loadRegion(id, band(route), 11, MAX_ZOOM) { f -> progress("Saving the map along the route… ${(f * 100).toInt()}%") }
                break
            } catch (e: Exception) {
                if (e.message?.contains("maximum allowed", ignoreCase = true) != true) throw e
                val oldest = savedRegions().filter { it != id }.minByOrNull { prefs.getLong("at:$it", 0) }
                    ?: throw IllegalStateException("this ride is too long to save offline in one go")
                removeRegion(oldest)
                removed += oldest
            }
        }
        prefs.edit().putBoolean(id, true).putLong("at:$id", System.currentTimeMillis()).apply()
        return removed
    }

    /** Region ids of the rides whose map is saved. */
    private fun savedRegions() = prefs.all.filter { (k, v) -> k.startsWith("ride-") && v == true }.keys

    private fun removeRegion(id: String) {
        tileStore.removeTileRegion(id)
        prefs.edit().remove(id).remove("at:$id").apply()
    }

    fun removeRide(rideId: String) {
        tileStore.removeTileRegion(regionId(rideId))
        prefs.edit().remove(regionId(rideId)).apply()
    }
}
