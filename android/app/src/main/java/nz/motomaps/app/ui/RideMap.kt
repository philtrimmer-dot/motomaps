package nz.motomaps.app.ui

import android.annotation.SuppressLint
import android.view.animation.LinearInterpolator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mapbox.android.gestures.MoveGestureDetector
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapView
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.expressions.generated.Expression
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.CircleLayer
import com.mapbox.maps.extension.style.layers.generated.LineLayer
import com.mapbox.maps.extension.style.layers.generated.SymbolLayer
import com.mapbox.maps.extension.style.layers.getLayerAs
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.getSourceAs
import com.mapbox.maps.plugin.animation.MapAnimationOptions
import com.mapbox.maps.plugin.animation.easeTo
import com.mapbox.maps.plugin.gestures.OnMoveListener
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.scalebar.scalebar
import nz.motomaps.app.data.MapOffline
import nz.motomaps.app.nav.Fix
import nz.motomaps.app.nav.Geo
import nz.motomaps.app.nav.LatLng
import nz.motomaps.app.nav.NavRoute

private const val GLIDE_MS = 1000L

/** Fractions of the map's height (top, bottom) and width (right). */
data class Insets(val top: Double = 0.3, val right: Double = 0.0, val bottom: Double = 0.2)

private fun routeFeatures(route: NavRoute, reached: Set<Int> = emptySet()): Pair<Feature, FeatureCollection> {
    val line = Feature.fromGeometry(LineString.fromLngLats(route.points.map { Point.fromLngLat(it.lng, it.lat) }))
    val stops = route.stops.mapIndexedNotNull { i, s ->
        // waypoints you've reached (or skipped) disappear; the finish stays until the end
        if (i in reached && i < route.stops.size - 1) return@mapIndexedNotNull null
        val p = route.points[s.index.coerceIn(0, route.points.size - 1)]
        Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply {
            addStringProperty("kind", when {
                i == 0 -> "start"; i == route.stops.size - 1 -> "end"; s.night -> "night"; s.fuel -> "fuel"; else -> "via"
            })
            // the same labels as the website: S, 1, 2, 3 … E
            addStringProperty("label", when (i) { 0 -> "S"; route.stops.size - 1 -> "E"; else -> "$i" })
        }
    }
    return line to FeatureCollection.fromFeatures(stops)
}

/** Planned line colours: red to preview a ride, blue while navigating (like the website's preview). */
private const val PREVIEW_COLOUR = "#ff4d3d"
private const val NAV_COLOUR = "#2f7bff"

private fun addRoute(style: Style, route: NavRoute, navigating: Boolean) {
    val (line, stops) = routeFeatures(route)
    // lineMetrics lets the ridden part of the line be trimmed away as you go
    style.addSource(GeoJsonSource.Builder("route").feature(line).lineMetrics(true).build())
    style.addSource(GeoJsonSource.Builder("stops").featureCollection(stops).build())
    style.addLayer(LineLayer("route-casing", "route").lineColor("#ffffff").lineWidth(if (navigating) 12.0 else 9.0).lineOpacity(0.9)
        .lineJoin(LineJoin.ROUND).lineCap(LineCap.ROUND))
    style.addLayer(LineLayer("route-line", "route").lineColor(if (navigating) NAV_COLOUR else PREVIEW_COLOUR)
        .lineWidth(if (navigating) 8.0 else 5.0).lineJoin(LineJoin.ROUND).lineCap(LineCap.ROUND))
    if (navigating) {
        // directions back to a missed waypoint, when there's signal to get them
        style.addSource(GeoJsonSource.Builder("detour").lineMetrics(true).build())
        style.addLayer(LineLayer("detour-casing", "detour").lineColor("#ffffff").lineWidth(11.0).lineJoin(LineJoin.ROUND).lineCap(LineCap.ROUND))
        style.addLayer(LineLayer("detour-line", "detour").lineColor("#9b5cff").lineWidth(7.0).lineJoin(LineJoin.ROUND).lineCap(LineCap.ROUND))
    }
    style.addLayer(CircleLayer("stops", "stops").circleRadius(11.0).circleStrokeColor("#ffffff").circleStrokeWidth(2.5)
        .circleColor(Expression.match {
            get("kind")
            literal("start"); color(0xFF3DDC97.toInt())
            literal("end"); color(0xFFE5484D.toInt())
            literal("night"); color(0xFFB48CFF.toInt())
            literal("fuel"); color(0xFFFFB020.toInt())
            color(0xFF5AB8FF.toInt())
        }))
    style.addLayer(SymbolLayer("stop-labels", "stops")
        .textField(Expression.get("label"))
        .textFont(listOf("DIN Pro Bold", "Arial Unicode MS Bold"))
        .textSize(13.0).textColor("#0f2a33")
        .textAllowOverlap(true).textIgnorePlacement(true))
}

private fun addRider(style: Style) {
    style.addSource(GeoJsonSource.Builder("me").build())
    // white with a dark ring, so it stands out on the blue line
    style.addLayer(CircleLayer("me-halo", "me").circleRadius(20.0).circleColor("#0f2a33").circleOpacity(0.25))
    style.addLayer(CircleLayer("me", "me").circleRadius(10.0).circleColor("#ffffff").circleStrokeColor("#0f2a33").circleStrokeWidth(4.0))
}

/**
 * The map (Mapbox Streets, like the website). With [follow] it keeps you in
 * view, heading up, like a sat nav; otherwise it shows the whole ride.
 */
@SuppressLint("ClickableViewAccessibility")
@Composable
fun RideMap(
    route: NavRoute?, fix: Fix?, follow: Boolean, modifier: Modifier = Modifier, recenter: Int = 0,
    /** Where to show the rider: the matching point on the planned line while on route. */
    snap: LatLng? = null,
    /** Share of the screen covered by panels on each side, kept clear when following. */
    insets: Insets = Insets(),
    /** Share of the route already ridden (0..1); that part of the line is hidden. */
    ridden: Double? = null,
    /** Waypoints reached or skipped, hidden from the map. */
    reached: Set<Int> = emptySet(),
    /** Directions back to a missed waypoint, drawn in purple. */
    detour: NavRoute? = null,
    /** Share of the detour already ridden (0..1); that part of the purple line is hidden. */
    detourRidden: Double? = null,
    /** Metres to the next turn, for zooming in as it comes up. */
    nextTurn: Double? = null,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val density = LocalDensity.current.density
    val mapView = remember { MapView(context).also { it.scalebar.enabled = false } }
    var styleReady by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(follow) }
    // a zoom you pinched to, kept while following until you tap re-centre
    var userZoom by remember { mutableStateOf<Double?>(null) }
    var autoZoom by remember { mutableDoubleStateOf(16.0) }

    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
        onDispose {
            lifecycle.removeObserver(obs)
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(route?.rideId, route?.builtAt) {
        val map = mapView.mapboxMap
        styleReady = false
        if (route == null) map.setCamera(CameraOptions.Builder().center(Point.fromLngLat(174.0, -41.0)).zoom(4.6).build())
        map.loadStyle(MapOffline.STYLE) { style ->
            route?.let { addRoute(style, it, follow) }
            if (follow) addRider(style)
            if (route != null && !follow && route.points.size >= 2) {
                val pad = 40.0 * density
                map.cameraForCoordinates(
                    route.points.map { Point.fromLngLat(it.lng, it.lat) },
                    CameraOptions.Builder().build(), EdgeInsets(pad, pad, pad, pad), null, null,
                ) { cam -> map.setCamera(cam) }
            }
            styleReady = true
        }
        if (follow) {
            mapView.gestures.addOnMoveListener(object : OnMoveListener {
                override fun onMoveBegin(detector: MoveGestureDetector) { following = false }
                override fun onMove(detector: MoveGestureDetector) = false
                override fun onMoveEnd(detector: MoveGestureDetector) {}
            })
            mapView.gestures.addOnScaleListener(object : com.mapbox.maps.plugin.gestures.OnScaleListener {
                override fun onScaleBegin(detector: com.mapbox.android.gestures.StandardScaleGestureDetector) {}
                override fun onScale(detector: com.mapbox.android.gestures.StandardScaleGestureDetector) {}
                override fun onScaleEnd(detector: com.mapbox.android.gestures.StandardScaleGestureDetector) {
                    userZoom = mapView.mapboxMap.cameraState.zoom
                }
            })
        }
    }

    // The rider glides from one GPS fix to the next (they come once a second), with the
    // camera moving at the same steady pace, so the dot stays put on screen.
    var shown by remember { mutableStateOf<Point?>(null) }
    var heading by remember { mutableStateOf<Double?>(null) }
    var shownRidden by remember { mutableDoubleStateOf(0.0) }
    fun trim(map: com.mapbox.maps.MapboxMap, f: Double) {
        val v = listOf(0.0, f.coerceIn(0.0, 1.0))
        map.style?.getLayerAs<LineLayer>("route-line")?.lineTrimOffset(v)
        map.style?.getLayerAs<LineLayer>("route-casing")?.lineTrimOffset(v)
    }
    LaunchedEffect(fix, styleReady) {
        if (!follow || !styleReady || fix == null) return@LaunchedEffect
        val map = mapView.mapboxMap
        val target = snap?.let { Point.fromLngLat(it.lng, it.lat) } ?: Point.fromLngLat(fix.lng, fix.lat)
        // GPS direction is unreliable when nearly stopped, so keep the last one then.
        if (fix.bearing != null && (fix.speed ?: 0.0) > 2.0) heading = fix.bearing
        val from = shown
        val glide = from != null && Geo.distance(from.latitude(), from.longitude(), target.latitude(), target.longitude()) < 2000
        // Zoom out with speed (more road ahead on the open road), and in again before a turn.
        val kmh = (fix.speed ?: 0.0) * 3.6
        val bySpeed = when { kmh < 35 -> 16.6; kmh < 60 -> 16.0; kmh < 85 -> 15.3; else -> 14.7 }
        val want = if (nextTurn != null && nextTurn < 400) maxOf(bySpeed, 16.4) else bySpeed
        autoZoom += (want - autoZoom).coerceIn(-0.08, 0.08)   // ease gently, no sudden jumps
        if (following) {
            map.easeTo(
                CameraOptions.Builder().center(target).zoom(userZoom ?: autoZoom).pitch(35.0)
                    .bearing(heading ?: map.cameraState.bearing)
                    // keep the rider clear of the panels, below the middle so you see more road ahead
                    .padding(EdgeInsets(mapView.height * insets.top, 0.0, mapView.height * insets.bottom, mapView.width * insets.right))
                    .build(),
                MapAnimationOptions.mapAnimationOptions {
                    duration(if (glide) GLIDE_MS else 0)
                    interpolator(LinearInterpolator())
                },
            )
        }
        val source = map.style?.getSourceAs<GeoJsonSource>("me")
        val rFrom = shownRidden
        val rTo = ridden ?: rFrom
        if (!glide) {
            shown = target
            source?.geometry(target)
            shownRidden = rTo
            trim(map, rTo)
            return@LaunchedEffect
        }
        val start = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val t = ((now - start) / 1e6 / GLIDE_MS).coerceAtMost(1.0)
            val p = Point.fromLngLat(
                from!!.longitude() + (target.longitude() - from.longitude()) * t,
                from.latitude() + (target.latitude() - from.latitude()) * t,
            )
            shown = p
            source?.geometry(p)
            shownRidden = rFrom + (rTo - rFrom) * t
            trim(map, shownRidden)
            if (t >= 1.0) break
        }
    }

    LaunchedEffect(recenter) { if (recenter > 0) { following = true; userZoom = null } }

    LaunchedEffect(reached, styleReady) {
        if (!styleReady || route == null) return@LaunchedEffect
        mapView.mapboxMap.style?.getSourceAs<GeoJsonSource>("stops")?.featureCollection(routeFeatures(route, reached).second)
    }
    LaunchedEffect(detour, styleReady) {
        if (!styleReady || !follow) return@LaunchedEffect
        val src = mapView.mapboxMap.style?.getSourceAs<GeoJsonSource>("detour") ?: return@LaunchedEffect
        src.featureCollection(FeatureCollection.fromFeatures(listOfNotNull(detour?.let { d ->
            Feature.fromGeometry(LineString.fromLngLats(d.points.map { Point.fromLngLat(it.lng, it.lat) }))
        })))
        // while heading back to a missed waypoint the planned line fades, so the purple way back stands out
        val style = mapView.mapboxMap.style
        style?.getLayerAs<LineLayer>("route-line")?.lineOpacity(if (detour != null) 0.35 else 1.0)
        style?.getLayerAs<LineLayer>("route-casing")?.lineOpacity(if (detour != null) 0.3 else 0.9)
    }
    // the part of the way back you've ridden disappears, like the planned line
    LaunchedEffect(detourRidden, detour, styleReady) {
        if (!styleReady || !follow) return@LaunchedEffect
        val v = listOf(0.0, (detourRidden ?: 0.0).coerceIn(0.0, 1.0))
        val style = mapView.mapboxMap.style
        style?.getLayerAs<LineLayer>("detour-line")?.lineTrimOffset(v)
        style?.getLayerAs<LineLayer>("detour-casing")?.lineTrimOffset(v)
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}
