package nz.motomaps.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.motomaps.app.data.*
import nz.motomaps.app.ui.*
import org.maplibre.android.MapLibre
import java.util.UUID

class MainActivity : ComponentActivity() {
    private lateinit var store: RideStore
    private lateinit var mapFile: MapFile

    private var screen by mutableStateOf<String?>(null)     // ride id, or null for the list
    private var busy by mutableStateOf<String?>(null)
    private var message by mutableStateOf<String?>(null)
    private var account by mutableStateOf<String?>(null)
    private var mapStatus by mutableStateOf<MapFile.Status?>(null)
    private var mapReady by mutableStateOf(false)
    private var mapMobileData by mutableStateOf(false)
    private var pendingStart: String? = null
    private var pendingSimulate = false

    private val openGpx = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importGpx(it) } }

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val id = pendingStart
        pendingStart = null
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true && id != null) NavService.start(this, id, pendingSimulate)
        else if (id != null) message = "MotoMaps needs your precise location to follow the route."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)
        enableEdgeToEdge()
        store = RideStore(this)
        mapFile = MapFile(this)
        mapReady = mapFile.ready
        account = runCatching { Cloud.userEmail(this) }.getOrNull()
        handleIntent(intent)

        lifecycleScope.launch {
            while (true) {
                mapStatus = mapFile.poll()
                mapReady = mapFile.ready
                delay(if (mapStatus?.running == true) 1000 else 4000)
            }
        }

        setContent {
            MotoTheme {
                val rides by store.rides.collectAsStateWithLifecycle()
                val routesChanged by store.routesChanged.collectAsStateWithLifecycle()
                val navRoute by NavService.route.collectAsStateWithLifecycle()
                val navState by NavService.state.collectAsStateWithLifecycle()
                val voice by NavService.voiceOn.collectAsStateWithLifecycle()
                val sim by NavService.simulator.collectAsStateWithLifecycle()
                val readyIds = remember(rides, routesChanged) { rides.filter { store.route(it.id) != null }.map { it.id }.toSet() }

                LaunchedEffect(navRoute != null) {
                    if (navRoute != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }

                val nr = navRoute
                val ride = screen?.let { id -> rides.firstOrNull { it.id == id } }
                when {
                    nr != null -> NavScreen(nr, navState, sim, voice, onVoice = { NavService.voiceOn.value = it }, onEnd = { NavService.stop(this) })
                    ride != null -> {
                        BackHandler { screen = null; message = null }
                        val route = remember(ride, routesChanged) { store.route(ride.id) }
                        RideScreen(
                            ride, route, busy, message, mapReady,
                            onBack = { screen = null; message = null },
                            onPrepare = { prepare(ride) },
                            onStart = { startRide(ride.id, false) },
                            onSimulate = { startRide(ride.id, true) },
                            onDelete = if (ride.from == "gpx") ({ store.delete(ride.id); screen = null }) else null,
                        )
                    }
                    else -> RidesScreen(
                        rides, readyIds, account, busy, message, mapStatus, mapReady, mapMobileData,
                        onSignIn = ::signIn,
                        onSignOut = { Cloud.signOut(this); account = null },
                        onRefresh = ::refresh,
                        onOpenGpx = { openGpx.launch(arrayOf("*/*")) },
                        onOpen = { screen = it.id; message = null },
                        onMapDownload = { mapFile.start(mapMobileData); mapStatus = mapFile.poll() },
                        onMapCancel = { mapFile.cancel(); mapStatus = null },
                        onMapDelete = { mapFile.delete(); mapReady = false },
                        onMapMobileData = { mapMobileData = it },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** A GPX file shared or opened from another app. */
    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) intent.data?.let { importGpx(it) }
        if (intent?.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { importGpx(it) }
        }
    }

    private fun displayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()?.removeSuffix(".gpx")?.removeSuffix(".GPX") ?: "GPX ride"

    private fun importGpx(uri: Uri) {
        lifecycleScope.launch {
            message = null
            try {
                val ride = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)!!.use { Gpx.parse(it, displayName(uri), "gpx-" + UUID.randomUUID()) }
                }
                store.save(ride)
                screen = ride.id
            } catch (e: Exception) {
                message = "Couldn't open that file: ${e.message ?: "it isn't a GPX file"}"
            }
        }
    }

    private fun signIn() {
        lifecycleScope.launch {
            message = null
            busy = "Signing in…"
            try {
                Cloud.signIn(this@MainActivity)
                account = Cloud.userEmail(this@MainActivity)
                busy = null
                refresh()
            } catch (e: Exception) {
                busy = null
                message = "Sign-in didn't work: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    private fun refresh() {
        lifecycleScope.launch {
            busy = "Getting your rides…"
            message = null
            try {
                val rides = Cloud.fetchRides(this@MainActivity)
                withContext(Dispatchers.IO) { store.replaceCloud(rides) }
                if (rides.isEmpty()) message = "No saved rides in your account yet."
            } catch (e: Exception) {
                message = "Couldn't get your rides: ${e.message ?: "no connection"}"
            }
            busy = null
        }
    }

    private fun prepare(ride: Ride) {
        lifecycleScope.launch {
            message = null
            busy = "Getting turn-by-turn directions…"
            try {
                val route = withContext(Dispatchers.IO) {
                    RouteBuilder.build(ride) { p -> lifecycleScope.launch(Dispatchers.Main) { busy = p } }
                }
                store.saveRoute(route)
            } catch (e: Exception) {
                message = "Couldn't get directions: ${e.message ?: "no connection"}. Try again when you have signal."
            }
            busy = null
        }
    }

    /** Location permission is needed for a simulated ride too, because Android ties the riding notification to it. */
    private fun startRide(id: String, simulate: Boolean) {
        val need = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            NavService.start(this, id, simulate)
        } else {
            pendingStart = id
            pendingSimulate = simulate
            askPermissions.launch(need.toTypedArray())
        }
    }
}
