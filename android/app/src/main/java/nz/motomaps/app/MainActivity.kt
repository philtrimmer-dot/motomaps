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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.motomaps.app.data.*
import nz.motomaps.app.ui.*
import com.mapbox.common.MapboxOptions
import java.util.UUID

class MainActivity : ComponentActivity() {
    private lateinit var store: RideStore
    private lateinit var mapOffline: MapOffline

    private var screen by mutableStateOf<String?>(null)     // ride id, or null for the list
    private var busy by mutableStateOf<String?>(null)
    private var message by mutableStateOf<String?>(null)
    private var account by mutableStateOf<String?>(null)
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
        MapboxOptions.accessToken = BuildConfig.MAPBOX_TOKEN
        enableEdgeToEdge()
        store = RideStore(this)
        mapOffline = MapOffline(this)
        account = runCatching { Cloud.userEmail(this) }.getOrNull()
        // Test builds only: lets the emulator demo show the signed-in home screen
        if (BuildConfig.SIMULATE) intent?.getStringExtra("demo_account")?.let { account = it }
        handleIntent(intent)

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
                            ride, route, busy, message, remember(route, busy) { mapOffline.hasRide(ride.id) },
                            onBack = { screen = null; message = null },
                            onPrepare = { prepare(ride) },
                            onStart = { startRide(ride.id, false) },
                            onSimulate = { if (BuildConfig.SIMULATE) startRide(ride.id, true) },
                            onDelete = if (ride.from == "gpx") ({ mapOffline.removeRide(ride.id); store.delete(ride.id); screen = null }) else null,
                        )
                    }
                    else -> RidesScreen(
                        rides, readyIds, account, busy, message,
                        onSignIn = ::signIn,
                        onSignOut = { Cloud.signOut(this); account = null },
                        onRefresh = ::refresh,
                        onOpenGpx = { openGpx.launch(arrayOf("*/*")) },
                        onOpen = { screen = it.id; message = null },
                        onSample = { screen = store.addSample().id; message = null },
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
                try {
                    mapOffline.saveRide(route) { p -> busy = p }
                } catch (e: Exception) {
                    message = "Directions are saved, but the map didn't finish saving (${e.message}). Try again on wifi."
                }
            } catch (e: Exception) {
                message = "Couldn't get directions: ${e.message ?: "no connection"}. Try again when you have signal."
            }
            busy = null
        }
    }

    private fun startRide(id: String, simulate: Boolean) {
        if (simulate) { NavService.start(this, id, simulate = true); return }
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
