package nz.motomaps.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import nz.motomaps.app.data.MapFile
import nz.motomaps.app.nav.Fix
import nz.motomaps.app.nav.NavRoute
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** Loads the map style from the app, pointing it at the NZ map file. */
fun mapStyle(context: Context): Style.Builder {
    val json = context.assets.open("style.json").bufferedReader().use { it.readText() }
        .replace("{{MAP_URL}}", MapFile(context).sourceUrl)
    return Style.Builder().fromJson(json)
}

private fun addRoute(style: Style, route: NavRoute) {
    val line = LineString.fromLngLats(route.points.map { Point.fromLngLat(it.lng, it.lat) })
    style.addSource(GeoJsonSource("route", Feature.fromGeometry(line)))
    style.addLayer(LineLayer("route-casing", "route").withProperties(
        lineColor("#ffffff"), lineWidth(9f), lineOpacity(0.9f), lineJoin(Property.LINE_JOIN_ROUND), lineCap(Property.LINE_CAP_ROUND)))
    style.addLayer(LineLayer("route-line", "route").withProperties(
        lineColor("#ff4d3d"), lineWidth(5f), lineJoin(Property.LINE_JOIN_ROUND), lineCap(Property.LINE_CAP_ROUND)))
    val stops = route.stops.mapIndexed { i, s ->
        val p = route.points[s.index.coerceIn(0, route.points.size - 1)]
        Feature.fromGeometry(Point.fromLngLat(p.lng, p.lat)).apply {
            addStringProperty("kind", when {
                i == 0 -> "start"; i == route.stops.size - 1 -> "end"; s.night -> "night"; s.fuel -> "fuel"; else -> "via"
            })
        }
    }
    style.addSource(GeoJsonSource("stops", FeatureCollection.fromFeatures(stops)))
    style.addLayer(CircleLayer("stops", "stops").withProperties(
        circleRadius(7f), circleStrokeColor("#ffffff"), circleStrokeWidth(2.5f),
        circleColor(Expression.match(Expression.get("kind"), Expression.literal("#5ab8ff"),
            Expression.stop("start", "#3ddc97"), Expression.stop("end", "#e5484d"),
            Expression.stop("night", "#b48cff"), Expression.stop("fuel", "#ffb020"))),
    ))
}

private fun fitRoute(map: MapLibreMap, route: NavRoute) {
    if (route.points.size < 2) return
    val b = LatLngBounds.Builder()
    route.points.forEach { b.include(LatLng(it.lat, it.lng)) }
    map.moveCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 80))
}

/**
 * The map. With [follow] it keeps you in view, heading up, like a sat nav;
 * otherwise it shows the whole ride.
 */
@SuppressLint("MissingPermission")
@Composable
fun RideMap(route: NavRoute?, fix: Fix?, follow: Boolean, modifier: Modifier = Modifier, recenter: Int = 0) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }

    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        onDispose {
            lifecycle.removeObserver(obs)
            mapView.onPause(); mapView.onStop(); mapView.onDestroy()
        }
    }

    LaunchedEffect(route?.rideId, route?.builtAt) {
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isAttributionEnabled = true
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isRotateGesturesEnabled = true
            if (route == null) m.cameraPosition = CameraPosition.Builder().target(LatLng(-41.0, 174.0)).zoom(4.6).build()
            m.setStyle(mapStyle(context)) { style ->
                route?.let { addRoute(style, it); if (!follow) fitRoute(m, it) }
                if (follow) {
                    val lc = m.locationComponent
                    lc.activateLocationComponent(
                        LocationComponentActivationOptions.builder(context, style).useDefaultLocationEngine(false).build())
                    lc.isLocationComponentEnabled = true
                    lc.renderMode = RenderMode.GPS
                    lc.cameraMode = CameraMode.TRACKING_GPS
                    lc.zoomWhileTracking(16.0)
                    lc.tiltWhileTracking(45.0)
                }
                styleReady = true
            }
        }
    }

    LaunchedEffect(fix, styleReady) {
        val m = map ?: return@LaunchedEffect
        if (!follow || !styleReady || fix == null) return@LaunchedEffect
        val loc = Location("gps").apply {
            latitude = fix.lat; longitude = fix.lng
            fix.speed?.let { speed = it.toFloat() }
            fix.accuracy?.let { accuracy = it.toFloat() }
            fix.bearing?.let { bearing = it.toFloat() }
            time = if (fix.time > 0) fix.time else System.currentTimeMillis()
        }
        m.locationComponent.forceLocationUpdate(loc)
    }

    LaunchedEffect(recenter) {
        if (recenter > 0 && follow && styleReady) map?.locationComponent?.let {
            it.cameraMode = CameraMode.TRACKING_GPS
            it.zoomWhileTracking(16.0)
            it.tiltWhileTracking(45.0)
        }
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}
