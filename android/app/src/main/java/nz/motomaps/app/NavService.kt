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
import nz.motomaps.app.data.RideStore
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

        private val _state = MutableStateFlow<NavState?>(null)
        val state: StateFlow<NavState?> = _state
        private val _route = MutableStateFlow<NavRoute?>(null)
        val route: StateFlow<NavRoute?> = _route
        val voiceOn = MutableStateFlow(true)

        /** Set while a simulated ride is running, so the screen can show its controls. */
        private val _sim = MutableStateFlow<Simulator?>(null)
        val simulator: StateFlow<Simulator?> = _sim

        /**
         * A real ride runs as a foreground service with GPS, so it keeps going with the
         * screen off. A simulated ride needs no GPS or location permission, so it runs
         * as a plain service while the app is open.
         */
        fun start(context: Context, rideId: String, simulate: Boolean = false) {
            val i = Intent(context, NavService::class.java).putExtra(EXTRA_RIDE, rideId).putExtra(EXTRA_SIMULATE, simulate)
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
        val id = intent?.getStringExtra(EXTRA_RIDE)
        val route = id?.let { RideStore(this).route(it) }
        if (route == null) { stopSelf(); return START_NOT_STICKY }
        val simulate = BuildConfig.SIMULATE && intent.getBooleanExtra(EXTRA_SIMULATE, false)
        if (!simulate) startForegroundNote(route.rideName)
        navigator = Navigator(route)
        spoken.clear()
        _route.value = route
        _state.value = null
        if (tts == null) tts = TextToSpeech(this) { ok ->
            ttsReady = ok == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale.forLanguageTag("en-NZ").takeIf { tts?.isLanguageAvailable(it)!! >= 0 } ?: Locale.UK
        }
        if (simulate) startSimulation(route) else startGps()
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

    private fun startSimulation(route: NavRoute) {
        lm?.removeUpdates(this)
        val sim = Simulator(route)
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

    private fun handle(fix: Fix) {
        val nav = navigator ?: return
        val s = nav.update(fix)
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
        if (s.offRoute && !wasOffRoute) say("off${s.progress.toInt() / 100}", "You've left the planned route.")
        if (!s.offRoute && wasOffRoute) say("back${s.progress.toInt() / 100}", "Back on the route.")
        wasOffRoute = s.offRoute
        if (s.offRoute) return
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
        if (s.finished) say("finish", "You've reached the end of the ride.")
    }

    override fun onDestroy() {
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
