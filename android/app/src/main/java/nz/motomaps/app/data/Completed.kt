package nz.motomaps.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import nz.motomaps.app.nav.Geo
import nz.motomaps.app.nav.LatLng
import nz.motomaps.app.nav.Polyline
import java.io.File

/** One recorded GPS point: position, elevation (or null) and time in ms. */
@Serializable
data class TrackPoint(val lat: Double, val lng: Double, val ele: Double? = null, val time: Long = 0)

/** Riding stats, the same fields the website works out from a recorded track. */
@Serializable
data class RideStats(
    /** Seconds from first to last point. */
    val elapsed: Double? = null,
    /** Seconds spent moving. */
    val moving: Double? = null,
    /** km/h while moving. */
    val avg: Double? = null,
    /** km/h, top speed held for about 10 seconds. */
    val max: Double? = null,
    /** Metres climbed. */
    val climb: Double? = null,
)

/**
 * A completed ride, in the same shape as the website's Completed rides
 * (planId and day tie it to the planned ride and the day of it).
 * The line is encoded at precision 5, thinned to about 3000 points.
 */
@Serializable
data class CompletedRide(
    val id: String,
    val planId: String? = null,
    val day: Int? = null,
    val name: String,
    val date: Long,
    val line: String,
    val dist: Double,
    val stats: RideStats = RideStats(),
    /** Saved to the account yet. Not part of the website's data. */
    val synced: Boolean = false,
) {
    companion object {
        /** Thins a line to at most [max] points, like the website's packLine. */
        fun packLine(c: List<LatLng>, max: Int = 3000): String {
            if (c.size < 2) return ""
            val step = maxOf(1, (c.size + max - 1) / max)
            return Polyline.encode(c.filterIndexed { i, _ -> i % step == 0 || i == c.size - 1 }, 5)
        }

        /** Distance and stats from a recorded track, worked out the same way as the website. */
        fun stats(raw: List<TrackPoint>): RideStats {
            var elapsed: Double? = null; var moving: Double? = null; var avg: Double? = null; var max: Double? = null; var climb: Double? = null
            val tt = raw.filter { it.time > 0 }
            if (tt.size > 1) {
                elapsed = (tt.last().time - tt.first().time) / 1000.0
                var mv = 0.0; var md = 0.0; var top = 0.0; var j = 0
                for (i in 1 until tt.size) {
                    val dt = (tt[i].time - tt[i - 1].time) / 1000.0
                    val d = Geo.distance(LatLng(tt[i - 1].lat, tt[i - 1].lng), LatLng(tt[i].lat, tt[i].lng))
                    if (dt > 0 && d / dt > 1) { mv += dt; md += d }
                    while (j < i && (tt[i].time - tt[j].time) / 1000.0 > 10) j++
                    var span = 0.0
                    for (k in j + 1..i) span += Geo.distance(LatLng(tt[k - 1].lat, tt[k - 1].lng), LatLng(tt[k].lat, tt[k].lng))
                    val sdt = (tt[i].time - tt[j].time) / 1000.0
                    if (sdt >= 8) { val v = span / sdt * 3.6; if (v > top && v < 300) top = v }
                }
                if (mv > 0) { moving = mv; avg = md / mv * 3.6 }
                if (top > 0) max = top
            }
            val ee = raw.mapNotNull { it.ele }
            if (ee.size > 1) {
                var up = 0.0; var base = ee[0]
                for (v in ee) { if (v - base > 3) { up += v - base; base = v } else if (v < base) base = v }
                climb = up
            }
            return RideStats(elapsed, moving, avg, max, climb)
        }

        fun distance(raw: List<TrackPoint>): Double {
            var d = 0.0
            for (i in 1 until raw.size) d += Geo.distance(LatLng(raw[i - 1].lat, raw[i - 1].lng), LatLng(raw[i].lat, raw[i].lng))
            return d
        }

        fun newId(): String = java.lang.Long.toString(System.currentTimeMillis(), 36) +
            java.lang.Long.toString((Math.random() * 1e9).toLong(), 36)

        fun from(raw: List<TrackPoint>, planId: String?, day: Int?, name: String) = CompletedRide(
            id = newId(), planId = planId, day = day, name = name,
            date = raw.firstOrNull { it.time > 0 }?.time ?: System.currentTimeMillis(),
            line = packLine(raw.map { LatLng(it.lat, it.lng) }),
            dist = distance(raw),
            stats = stats(raw),
        )
    }
}

/**
 * Completed rides on the phone, plus where you're up to in each planned ride
 * (how many days are done), and the track being recorded right now.
 */
class CompletedStore private constructor(context: Context) {
    companion object {
        @Volatile private var instance: CompletedStore? = null
        /** One shared store, so the rides list updates as soon as a ride is saved. */
        fun get(context: Context): CompletedStore =
            instance ?: synchronized(this) { instance ?: CompletedStore(context.applicationContext).also { instance = it } }
    }

    private val dir = File(context.filesDir, "completed").apply { mkdirs() }
    private val trackDir = File(context.filesDir, "tracks").apply { mkdirs() }
    private val progressFile = File(context.filesDir, "progress.json")
    private val json = Ride.json

    private val _rides = MutableStateFlow(load())
    val rides: StateFlow<List<CompletedRide>> = _rides

    private val _daysDone = MutableStateFlow(loadProgress())
    /** Planned ride id to the number of days already completed. */
    val daysDone: StateFlow<Map<String, Int>> = _daysDone

    private fun load(): List<CompletedRide> = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { runCatching { json.decodeFromString(CompletedRide.serializer(), it.readText()) }.getOrNull() }
        .sortedByDescending { it.date }

    private fun loadProgress(): Map<String, Int> = runCatching {
        json.decodeFromString<Map<String, Int>>(progressFile.readText())
    }.getOrDefault(emptyMap())

    fun save(ride: CompletedRide, track: List<TrackPoint>? = null) {
        File(dir, ride.id + ".json").writeText(json.encodeToString(CompletedRide.serializer(), ride))
        track?.let { File(trackDir, ride.id + ".json").writeText(json.encodeToString(ListSerializer(TrackPoint.serializer()), it)) }
        _rides.value = load()
    }

    fun track(id: String): List<TrackPoint> = runCatching {
        json.decodeFromString(ListSerializer(TrackPoint.serializer()), File(trackDir, "$id.json").readText())
    }.getOrDefault(emptyList())

    fun markSynced(ids: Collection<String>) {
        _rides.value.filter { it.id in ids && !it.synced }.forEach { save(it.copy(synced = true)) }
    }

    /** Adds rides from the account that aren't on the phone yet. */
    fun mergeFromCloud(cloud: List<CompletedRide>) {
        val have = _rides.value.map { it.id }.toSet()
        cloud.filter { it.id !in have }.forEach { save(it.copy(synced = true)) }
    }

    fun setDaysDone(planId: String, days: Int) {
        val m = _daysDone.value.toMutableMap()
        if (days <= 0) m.remove(planId) else m[planId] = days
        progressFile.writeText(json.encodeToString(m))
        _daysDone.value = m
    }

    /** The ride being recorded, written every so often so a crash doesn't lose it. */
    private val liveFile = File(context.filesDir, "recording.json")

    fun saveLive(track: List<TrackPoint>) {
        runCatching { liveFile.writeText(json.encodeToString(ListSerializer(TrackPoint.serializer()), track)) }
    }

    fun clearLive() { liveFile.delete() }
}
