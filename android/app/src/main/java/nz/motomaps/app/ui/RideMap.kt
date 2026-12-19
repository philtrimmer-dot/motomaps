package nz.motomaps.app.ui

import android.annotation.SuppressLint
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
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.getSourceAs
import com.mapbox.maps.plugin.animation.MapAnimationOptions
import com.mapbox.maps.plugin.animation.easeTo
import com.mapbox.maps.plugin.gestures.OnMoveListener
import com.mapbox.maps.plugin.gestures.gestures
import nz.motomaps.app.data.MapOffline
import nz.motomaps.app.nav.Fix
import nz.motomaps.app.nav.NavRoute

private fun routeFeatures(route: NavRoute): Pair<Feature, FeatureCollection> {
    val line = Feature.fromGeometry(LineString.fromLngLats(route.points.map { Point.fromLngLat(it.lng, it.lat) }))
    val stops = route.stops.mapIndexed { i, s ->
        val p = route.points[s.index.coerceIn(0, route.points.size - 1)]
        Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply {
            addStringProperty("kind", when {
                i == 0 -> "start"; i == route.stops.size - 1 -> "end"; s.night -> "night"; s.fuel -> "fuel"; else -> "via"
            })
        }
    }
    return line to FeatureCollection.fromFeatures(stops)
}

private fun addRoute(style: Style, route: NavRoute) {
    val (line, stops) = routeFeatures(route)
    style.addSource(GeoJsonSource.Builder("route").feature(line).build())
    style.addSource(GeoJsonSource.Builder("stops").featureCollection(stops).build())
    style.addLayer(LineLayer("route-casing", "route").lineColor("#ffffff").lineWidth(9.0).lineOpacity(0.9)
        .lineJoin(LineJoin.ROUND).lineCap(LineCap.ROUND))
    style.addLayer(LineLayer("route-line", "route").lineColor("#ff4d3d").lineWidth(5.0)
        .lineJoin(LineJoin.ROUND).lineCap(LineCap.ROUND))
    style.addLayer(CircleLayer("stops", "stops").circleRadius(7.0).circleStrokeColor("#ffffff").circleStrokeWidth(2.5)
        .circleColor(Expression.match {
            get("kind")
            literal("start"); color(0xFF3DDC97.toInt())
            literal("end"); color(0xFFE5484D.toInt())
            literal("night"); color(0xFFB48CFF.toInt())
            literal("fuel"); color(0xFFFFB020.toInt())
            color(0xFF5AB8FF.toInt())
        }))
}

private fun addRider(style: Style) {
    style.addSource(GeoJsonSource.Builder("me").build())
    style.addLayer(CircleLayer("me-halo", "me").circleRadius(18.0).circleColor("#5ab8ff").circleOpacity(0.25))
    style.addLayer(CircleLayer("me", "me").circleRadius(9.0).circleColor("#1e88ff").circleStrokeColor("#ffffff").circleStrokeWidth(3.0))
}

/**
 * The map (Mapbox Streets, like the website). With [follow] it keeps you in
 * view, heading up, like a sat nav; otherwise it shows the whole ride.
 */
@SuppressLint("ClickableViewAccessibility")
@Composable
fun RideMap(route: NavRoute?, fix: Fix?, follow: Boolean, modifier: Modifier = Modifier, recenter: Int = 0) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val density = LocalDensity.current.density
    val mapView = remember { MapView(context) }
    var styleReady by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(follow) }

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
            route?.let { addRoute(style, it) }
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
        if (follow) mapView.gestures.addOnMoveListener(object : OnMoveListener {
            override fun onMoveBegin(detector: MoveGestureDetector) { following = false }
            override fun onMove(detector: MoveGestureDetector) = false
            override fun onMoveEnd(detector: MoveGestureDetector) {}
        })
    }

    LaunchedEffect(fix, styleReady) {
        if (!follow || !styleReady || fix == null) return@LaunchedEffect
        val map = mapView.mapboxMap
        val pt = Point.fromLngLat(fix.lng, fix.lat)
        map.style?.getSourceAs<GeoJsonSource>("me")?.geometry(pt)
        if (following) {
            map.easeTo(
                CameraOptions.Builder().center(pt).zoom(16.0).pitch(35.0)
                    .bearing(fix.bearing ?: map.cameraState.bearing)
                    // put the rider a little below the middle, clear of the panels at the bottom,
                    // so you see more of the road ahead
                    .padding(EdgeInsets(mapView.height * 0.32, 0.0, mapView.height * 0.22, 0.0))
                    .build(),
                MapAnimationOptions.mapAnimationOptions { duration(900) },
            )
        }
    }

    LaunchedEffect(recenter) { if (recenter > 0) following = true }

    AndroidView(factory = { mapView }, modifier = modifier)
}
