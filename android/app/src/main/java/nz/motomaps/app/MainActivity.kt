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
import nz.motomaps.app.nav.StartFrom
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
    private var update by mutableStateOf<Updater.Version?>(null)
    private var updateProgress by mutableStateOf<Float?>(null)
    private var updateError by mutableStateOf<String?>(null)
    private var updateFile: java.io.File? = null
    private var pendingFrom: StartFrom = StartFrom.Start
    private lateinit var completedStore: CompletedStore

    private val openGpx = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importGpx(it) } }

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val id = pendingStart
        pendingStart = null
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true && id != null) NavService.start(this, id, pendingSimulate, pendingFrom)
        else if (id != null) message = "MotoMaps needs your precise location to follow the route."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapboxOptions.accessToken = BuildConfig.MAPBOX_TOKEN
        OfflineRouting.init(this)
        checkRouting()
        // completed rides saved without signal go up as soon as the app opens with it
        Sync.push(this)
        enableEdgeToEdge()
        store = RideStore(this)
        mapOffline = MapOffline(this)
        completedStore = CompletedStore.get(this)
        account = runCatching { Cloud.userEmail(this) }.getOrNull()
        // Test builds only: lets the emulator demo show the signed-in home screen
        if (BuildConfig.SIMULATE) intent?.getStringExtra("demo_account")?.let { account = it }
        handleIntent(intent)
        lifecycleScope.launch { update = Updater.check() }

        setContent {
            MotoTheme {
                val rides by store.rides.collectAsStateWithLifecycle()
                val routesChanged by store.routesChanged.collectAsStateWithLifecycle()
                val navRoute by NavService.route.collectAsStateWithLifecycle()
                val navState by NavService.state.collectAsStateWithLifecycle()
                val voice by NavService.voiceOn.collectAsStateWithLifecycle()
                val sim by NavService.simulator.collectAsStateWithLifecycle()
                val detour by NavService.detour.collectAsStateWithLifecycle()
                val completed by completedStore.rides.collectAsStateWithLifecycle()
                val daysDone by completedStore.daysDone.collectAsStateWithLifecycle()
                val routes = remember(rides, routesChanged) { rides.mapNotNull { r -> store.route(r.id)?.let { r.id to it } }.toMap() }
                val readyIds = routes.keys
                val lines = remember(routes) { routes.mapValues { it.value.points } }

                LaunchedEffect(navRoute != null) {
                    if (navRoute != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }

                val nr = navRoute
                val ride = screen?.let { id -> rides.firstOrNull { it.id == id } }
                androidx.compose.foundation.layout.Box {
                    when {
                        nr != null -> NavScreen(
                            nr, navState, sim, voice, detour,
                            onVoice = { NavService.voiceOn.value = it },
                            onSkip = { NavService.skipWaypoint() },
                            onEndDay = { NavService.endDay(); NavService.endRide(this@MainActivity, save = false) },
                            onEnd = { save -> NavService.endRide(this@MainActivity, save) },
                        )
                        ride != null -> {
                            BackHandler { screen = null; message = null }
                            val route = remember(ride, routesChanged) { store.route(ride.id) }
                            RideScreen(
                                ride, route, busy, message, remember(route, busy) { mapOffline.hasRide(ride.id) },
                                daysDone = (daysDone[ride.id] ?: 0).coerceAtMost(ride.days - 1),
                                onBack = { screen = null; message = null },
                                onPrepare = { prepare(ride) },
                                onStart = { from -> startRide(ride.id, false, from) },
                                onSimulate = { from -> if (BuildConfig.SIMULATE) startRide(ride.id, true, from) },
                                onStartOver = { completedStore.setDaysDone(ride.id, 0) },
                                onDelete = if (ride.from == "gpx") ({ mapOffline.removeRide(ride.id); store.delete(ride.id); screen = null }) else null,
                            )
                        }
                        else -> RidesScreen(
                            rides, readyIds, lines, daysDone, completed, account, busy, message,
                            onSignIn = ::signIn,
                            onSignOut = { Cloud.signOut(this@MainActivity); account = null },
                            onRefresh = { refresh() },
                            onOpenGpx = { openGpx.launch(arrayOf("*/*")) },
                            onOpen = { screen = it.id; message = null },
                            onSample = { screen = store.addSample().id; message = null },
                            refreshing = pulling,
                            onPull = ::pullRefresh,
                            routing = RoutingStatus(
                                installedBuilt = routingInstalled?.built,
                                progress = routingProgress,
                                sizeMb = routingLatest?.gzBytes?.let { (it / 1_000_000).toInt() },
                                updateAvailable = routingLatest != null && routingInstalled != null && routingLatest?.version != routingInstalled?.version,
                                error = routingError,
                            ),
                            onRoutingDownload = ::downloadRouting,
                        )
                    }

                    val u = update
                    if (nr == null && u != null) UpdateBanner(
                        u.versionName, updateProgress, updateError,
                        onUpdate = { installUpdate(u) },
                        onLater = { update = null },
                        modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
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

    private var pulling by mutableStateOf(false)
    private var routingInstalled by mutableStateOf<OfflineRouting.Info?>(null)
    private var routingLatest by mutableStateOf<OfflineRouting.Info?>(null)
    private var routingProgress by mutableStateOf<Float?>(null)
    private var routingError by mutableStateOf<String?>(null)

    private fun checkRouting() {
        routingInstalled = OfflineRouting.installed()
        lifecycleScope.launch {
            routingLatest = withContext(Dispatchers.IO) { runCatching { OfflineRouting.latest() }.getOrNull() } ?: routingLatest
        }
    }

    /** Downloads New Zealand's road data for offline detours. */
    private fun downloadRouting() {
        if (routingProgress != null) return
        routingError = null
        routingProgress = 0f
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val info = routingLatest ?: OfflineRouting.latest()
                    OfflineRouting.download(info) { p -> lifecycleScope.launch(Dispatchers.Main) { if (routingProgress != null) routingProgress = p } }
                }
                routingInstalled = OfflineRouting.installed()
            } catch (e: Exception) {
                routingError = "The road data didn't finish downloading (${e.message ?: "no connection"}). Try again on wifi."
            }
            routingProgress = null
        }
    }

    /** Swipe down on the rides list: latest rides if signed in, completed-ride sync, and an update check. */
    private fun pullRefresh() {
        if (pulling) return
        pulling = true
        lifecycleScope.launch {
            if (account != null) refresh().join()
            update = Updater.check() ?: update
            checkRouting()
            pulling = false
        }
    }

    private fun refresh(): kotlinx.coroutines.Job {
        return lifecycleScope.launch {
            busy = "Getting your rides…"
            message = null
            try {
                val rides = Cloud.fetchRides(this@MainActivity)
                withContext(Dispatchers.IO) { store.replaceCloud(rides) }
                runCatching { Sync.pushNow(this@MainActivity) }.onFailure {
                    message = "Your rides are up to date, but completed rides couldn't be saved to your account (${it.message})."
                }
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
                    val removed = mapOffline.saveRide(route) { p -> busy = p }
                    if (removed.isNotEmpty()) {
                        val names = store.rides.value.filter { MapOffline.regionId(it.id) in removed }.map { it.name }
                        message = "To make room, the saved map was removed from: " +
                            (names.ifEmpty { listOf("${removed.size} older ride(s)") }).joinToString(", ") +
                            ". Open them and tap Get ready for offline again before riding them."
                    }
                } catch (e: Exception) {
                    message = "Directions are saved, but the map didn't finish saving (${e.message}). Try again on wifi."
                }
            } catch (e: Exception) {
                message = "Couldn't get directions: ${e.message ?: "no connection"}. Try again when you have signal."
            }
            busy = null
        }
    }

    private fun installUpdate(v: Updater.Version) {
        updateFile?.takeIf { it.exists() }?.let {
            if (Updater.canInstall(this)) Updater.install(this, it) else Updater.openInstallSetting(this)
            return
        }
        lifecycleScope.launch {
            updateError = null
            updateProgress = 0f
            try {
                val f = Updater.download(this@MainActivity, v) { updateProgress = it }
                updateFile = f
                updateProgress = null
                if (Updater.canInstall(this@MainActivity)) Updater.install(this@MainActivity, f)
                else {
                    updateError = "Allow MotoMaps to install apps on the next screen, then come back and tap Update."
                    Updater.openInstallSetting(this@MainActivity)
                }
            } catch (e: Exception) {
                updateProgress = null
                updateError = "The download didn't finish (${e.message ?: "no connection"}). Tap Update to try again."
            }
        }
    }

    private fun startRide(id: String, simulate: Boolean, from: StartFrom) {
        if (simulate) { NavService.start(this, id, simulate = true, from = from); return }
        val need = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            NavService.start(this, id, simulate, from)
        } else {
            pendingStart = id
            pendingSimulate = simulate
            pendingFrom = from
            askPermissions.launch(need.toTypedArray())
        }
    }
}
