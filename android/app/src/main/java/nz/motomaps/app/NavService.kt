package nz.motomaps.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import nz.motomaps.app.data.CompletedRide
import nz.motomaps.app.data.CompletedStore
import nz.motomaps.app.data.RideStore
import nz.motomaps.app.data.Sync
import nz.motomaps.app.data.TrackPoint
import nz.motomaps.app.data.Valhalla
import nz.motomaps.app.data.Waypoint
import nz.motomaps.app.nav.*
import java.util.Locale

/**
 * Keeps GPS running while you ride, also with the screen off, and works out
 * where you are on the planned line. Needs no signal.
 */
class NavService : Service(), LocationListener {
    companion object {
        private const val CHANNEL = "riding"
        private const val NOTE_ID = 1
        const val EXTRA_RIDE = "ride"
        const val EXTRA_SIMULATE = "simulate"
        const val EXTRA_FROM = "from"          // "start", "here" or "day"
        const val EXTRA_DAY = "day"

        private val _state = MutableStateFlow<NavState?>(null)
        val state: StateFlow<NavState?> = _state
        private val _route = MutableStateFlow<NavRoute?>(null)
        val route: StateFlow<NavRoute?> = _route
        val voiceOn = MutableStateFlow(true)

        /** Set while a simulated ride is running, so the screen can show its controls. */
        private val _sim = MutableStateFlow<Simulator?>(null)
        val simulator: StateFlow<Simulator?> = _sim

        /** Directions back to a missed waypoint, worked out when there's signal. */
        private val _detour = MutableStateFlow<NavRoute?>(null)
        val detour: StateFlow<NavRoute?> = _detour

        /** The running service, so the riding screen can skip a waypoint or end the day. */
        private var current: NavService? = null

        /** Skips the next waypoint. Only ever called when the rider taps Skip. */
        fun skipWaypoint() { current?.skip() }

        /** Saves the day just ridden to Completed rides. Returns the day number saved. */
        fun endDay(): Int? = current?.finishDay()

        /** Ends the ride, saving what was ridden to Completed rides when [save] is true. */
        fun endRide(context: Context, save: Boolean) {
            current?.finishRide(save)
            stop(context)
        }

        /**
         * A real ride runs as a foreground service with GPS, so it keeps going with the
         * screen off. A simulated ride needs no GPS or location permission, so it runs
         * as a plain service while the app is open.
         */
        fun start(context: Context, rideId: String, simulate: Boolean = false, from: StartFrom = StartFrom.Start) {
            val i = Intent(context, NavService::class.java).putExtra(EXTRA_RIDE, rideId).putExtra(EXTRA_SIMULATE, simulate)
                .putExtra(EXTRA_FROM, when (from) { StartFrom.Start -> "start"; StartFrom.Here -> "here"; is StartFrom.Day -> "day" })
                .putExtra(EXTRA_DAY, (from as? StartFrom.Day)?.day ?: 1)
            if (simulate) context.startService(i) else context.startForegroundService(i)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, NavService::class.java))
        }
    }

    private var navigator: Navigator? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val spoken = HashSet<String>()
    private var wasOffRoute = false
    private var lm: LocationManager? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        nz.motomaps.app.data.OfflineRouting.init(this)
        val id = intent?.getStringExtra(EXTRA_RIDE)
        val route = id?.let { RideStore(this).route(it) }
        if (route == null) { stopSelf(); return START_NOT_STICKY }
        val simulate = BuildConfig.SIMULATE && intent.getBooleanExtra(EXTRA_SIMULATE, false)
        if (!simulate) startForegroundNote(route.rideName)
        val from = when (intent.getStringExtra(EXTRA_FROM)) {
            "here" -> StartFrom.Here
            "day" -> StartFrom.Day(intent.getIntExtra(EXTRA_DAY, 1))
            else -> StartFrom.Start
        }
        current = this
        navigator = Navigator(route, from)
        startDay = (from as? StartFrom.Day)?.day ?: 1
        track.clear()
        dayStart = 0
        clearDetour()
        completed = CompletedStore.get(this)
        spoken.clear()
        _route.value = route
        _state.value = null
        if (tts == null) tts = TextToSpeech(this) { ok ->
            ttsReady = ok == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale.forLanguageTag("en-NZ").takeIf { tts?.isLanguageAvailable(it)!! >= 0 } ?: Locale.UK
        }
        if (simulate) startSimulation(route, from) else startGps()
        return START_NOT_STICKY
    }

    private fun startForegroundNote(name: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Riding", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val note: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_moto)
            .setContentTitle("Riding: $name")
            .setContentText("MotoMaps is following your planned route")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(NOTE_ID, note)
    }

    private val handler = android.os.Handler(Looper.getMainLooper())
    private var simTick: Runnable? = null

    private fun startSimulation(route: NavRoute, from: StartFrom) {
        lm?.removeUpdates(this)
        val sim = Simulator(route)
        if (from is StartFrom.Day) sim.jumpTo(route.cum[route.stops[route.stops.indices.filter { it > 0 && route.stops[it].night }
            .getOrElse(from.day - 2) { 0 }].index.coerceIn(0, route.cum.size - 1)])
        _sim.value = sim
        simTick?.let { handler.removeCallbacks(it) }
        val tick = object : Runnable {
            override fun run() {
                handle(sim.step(System.currentTimeMillis()))
                handler.postDelayed(this, 1000)
            }
        }
        simTick = tick
        handler.post(tick)
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        _sim.value = null
        val m = getSystemService(LocationManager::class.java)
        lm = m
        m.removeUpdates(this)
        try {
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            m.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { onLocationChanged(it) }
        } catch (e: SecurityException) {
            stopSelf()
        }
    }

    override fun onLocationChanged(loc: Location) {
        if (_sim.value != null) return
        handle(Fix(
            lat = loc.latitude, lng = loc.longitude,
            speed = if (loc.hasSpeed()) loc.speed.toDouble() else null,
            accuracy = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
            altitude = if (loc.hasAltitude()) loc.altitude else null,
            bearing = if (loc.hasBearing()) loc.bearing.toDouble() else null,
            time = loc.time,
        ))
    }

    // ---- recording ----
    private val track = ArrayList<TrackPoint>()
    /** Index in [track] where the current day started. */
    private var dayStart = 0
    private var startDay = 1
    private var completed: CompletedStore? = null

    private fun record(fix: Fix) {
        val t = TrackPoint(fix.lat, fix.lng, fix.altitude, if (fix.time > 0) fix.time else System.currentTimeMillis())
        val last = track.lastOrNull()
        // skip standing still and GPS noise: keep a point every 5 m
        if (last != null && Geo.distance(LatLng(last.lat, last.lng), LatLng(t.lat, t.lng)) < 5) return
        track += t
        if (track.size % 30 == 0) completed?.saveLive(track)
    }

    private fun saveDay(day: Int?, from: Int, partial: Boolean = false): CompletedRide? {
        val r = _route.value ?: return null
        val part = track.subList(from.coerceAtMost(track.size), track.size).toList()
        if (part.size < 2) return null
        val multi = r.stops.drop(1).dropLast(1).any { it.night }
        // A ride ended part way is kept as what you rode, without ticking off the plan
        // (or its day), so you can still ride the rest of it.
        val c = if (partial) CompletedRide.from(part, null, null, "${r.rideName}${if (multi && day != null) ", day $day" else ""} (part)")
        else CompletedRide.from(part, r.rideId, if (multi) day else null,
            if (multi && day != null) "${r.rideName}, day $day" else r.rideName)
        completed?.save(c, part)
        Sync.push(this)
        return c
    }

    private var lastDayEnded: Int? = null

    fun finishDay(): Int? {
        val s = _state.value ?: return null
        val day = s.dayEnded ?: return null
        if (lastDayEnded == day) return day
        saveDay(day, dayStart)
        lastDayEnded = day
        dayStart = track.size
        completed?.setDaysDone(_route.value?.rideId ?: return day, day)
        return day
    }

    fun finishRide(save: Boolean) {
        val r = _route.value
        if (save && r != null) {
            val s = _state.value
            val day = s?.day ?: startDay
            val done = s?.finished == true
            saveDay(day, dayStart, partial = !done)
            // the whole ride is done: next time it starts from day 1 again
            if (done) completed?.setDaysDone(r.rideId, 0)
        }
        completed?.clearLive()
    }

    fun skip() {
        navigator?.skip()
        clearDetour()
        lastDetourTry = 0
    }

    // ---- directions back to a missed waypoint ----
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    private var detourNav: Navigator? = null
    private var detourTarget: Int? = null
    private var detourBusy = false
    private var lastDetourTry = 0L

    private fun clearDetour() {
        detourNav = null
        detourTarget = null
        _detour.value = null
    }

    private fun askForDetour(fix: Fix, target: Int, route: NavRoute) {
        val now = System.currentTimeMillis()
        if (detourBusy || now - lastDetourTry < 20_000) return
        lastDetourTry = now
        detourBusy = true
        val stop = route.stops[target]
        val to = route.points[stop.index.coerceIn(0, route.points.size - 1)]
        val mode = route.mode?.takeIf { it in setOf("fast", "short", "nohwy", "twisty") } ?: "fast"
        scope.launch {
            val d = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val body = Valhalla.request(listOf(Waypoint(fix.lat, fix.lng), Waypoint(to.lat, to.lng)), mode)
                    val t0 = Valhalla.parseTrip(Valhalla.post(body, preferPhone = true))
                    // lane arrows for the way back too, when the map has them
                    val found = runCatching { if (!Valhalla.lastWasOffline) Thread.sleep(1100); Valhalla.lanes(Valhalla.post(Valhalla.osrm(body), preferPhone = true)) }.getOrDefault(emptyList())
                    val t = Valhalla.Trip(t0.points, t0.maneuvers.map { m ->
                        val at = t0.points[m.index.coerceIn(0, t0.points.size - 1)]
                        found.minByOrNull { Geo.distance(it.first, at) }?.takeIf { Geo.distance(it.first, at) <= 25 && it.second.size > 1 }
                            ?.let { m.copy(lanes = it.second) } ?: m
                    }, t0.legStart, t0.length, t0.time)
                    NavRoute(
                        rideId = route.rideId + "-detour", rideName = stop.name,
                        shape = Polyline.encode(t.points, 6), maneuvers = t.maneuvers,
                        stops = listOf(Stop(0, "Here"), Stop(t.points.size - 1, stop.name, night = stop.night, fuel = stop.fuel)),
                        distance = t.length, duration = t.time, builtAt = System.currentTimeMillis(), source = "valhalla",
                    )
                }
            }.getOrNull()
            detourBusy = false
            val s = _state.value
            if (d != null && s != null && s.offRoute && s.target == target) {
                detourNav = Navigator(d, StartFrom.Here)
                detourTarget = target
                _detour.value = d
            }
        }
    }

    private fun handle(fix: Fix) {
        val nav = navigator ?: return
        val route = _route.value ?: return
        record(fix)
        var s = nav.update(fix)
        if (!s.offRoute || s.finished || s.target == null || s.target != detourTarget) {
            if (detourNav != null && (!s.offRoute || s.target != detourTarget)) clearDetour()
        }
        if (s.offRoute && s.target != null) {
            val dn = detourNav
            if (dn != null) {
                val ds = dn.update(fix)
                if (ds.offRoute && !ds.finished) askForDetour(fix, s.target!!, route)
                else {
                    // distances and times go by the way back, then the rest of the plan
                    val after = (route.length - nav.alongStop(s.target!!)).coerceAtLeast(0.0)
                    val back = ds.remaining
                    val d = dn.route
                    s = s.copy(
                        next = ds.next, distanceToNext = ds.distanceToNext, then = ds.then, viaDetour = true,
                        distanceToStop = back, remaining = back + after,
                        remainingTime = RideInfo.timeFor(d, back) + RideInfo.timeFor(route, after),
                        detourProgress = ds.progress,
                    )
                }
            } else askForDetour(fix, s.target!!, route)
        }
        _state.value = s
        announce(s)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    private fun say(key: String, text: String?) {
        if (text.isNullOrBlank() || !voiceOn.value || !ttsReady || !spoken.add(key)) return
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, key)
    }

    /** Spoken prompts: an early warning, then the turn itself. */
    private fun announce(s: NavState) {
        val name = s.target?.let { _route.value?.stops?.getOrNull(it)?.name }
        if (s.offRoute && !wasOffRoute) say("off${s.progress.toInt() / 100}",
            if (s.target == 0) "Heading to the start." else if (name != null) "You've left the route. Heading back to $name." else "You've left the planned route.")
        if (!s.offRoute && wasOffRoute) say("back${s.progress.toInt() / 100}", "Back on the route.")
        wasOffRoute = s.offRoute
        s.dayEnded?.let { say("day$it", "You've reached tonight's stop. Tap End day when you're done riding.") }
        if (s.offRoute && !s.viaDetour) return
        val m = s.next ?: return
        val speed = s.fix?.speed ?: 0.0
        val early = if (speed > 22) 1000.0 else 400.0   // ~80 km/h
        val now = (speed * 5).coerceIn(40.0, 150.0)       // about five seconds out
        val d = s.distanceToNext
        val alert = m.verbalAlert ?: m.verbalPre
        if (d in (now + 150)..early) say("a${m.index}", "In ${Format.spokenDistance(d)}, ${alert?.replaceFirstChar { it.lowercase() }}")
        if (d <= now) {
            val then = s.then?.verbalAlert?.let { " Then ${it.replaceFirstChar { c -> c.lowercase() }}" } ?: ""
            say("n${m.index}", (m.verbalPre ?: m.text) + then)
        }
        s.nextStop?.let { st ->
            if (s.distanceToStop < 300) say("s${st.index}", if (st.night) "Approaching ${st.name}, tonight's stop." else "Approaching ${st.name}.")
        }
        if (s.finished) say("finish", "You've reached the end of the ride. Tap End ride to save it.")
    }

    override fun onDestroy() {
        if (current === this) current = null
        scope.cancel()
        clearDetour()
        lm?.removeUpdates(this)
        simTick?.let { handler.removeCallbacks(it) }
        _sim.value = null
        tts?.shutdown()
        tts = null
        _route.value = null
        _state.value = null
        super.onDestroy()
    }
}
