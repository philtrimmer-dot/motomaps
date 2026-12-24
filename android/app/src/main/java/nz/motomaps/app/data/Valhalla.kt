package nz.motomaps.app.data

import kotlinx.serialization.json.*
import nz.motomaps.app.nav.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Asks the same Valhalla server the website uses for the route through a ride's
 * via points, this time with turn-by-turn instructions, while there is signal.
 */
object Valhalla {
    const val SERVER = "https://valhalla1.openstreetmap.de/"

    /** Route styles, the same settings as the website. */
    private fun costingOptions(mode: String): JsonObject = when (mode) {
        "short" -> buildJsonObject { put("shortest", true) }
        "nohwy" -> buildJsonObject { put("use_highways", 0.2); put("use_tolls", 0); put("use_primary", 0.5) }
        "twisty" -> buildJsonObject { put("use_highways", 0.2); put("use_tolls", 0); put("use_primary", 0.2) }
        else -> buildJsonObject { }
    }

    fun request(wps: List<Waypoint>, mode: String): String {
        val costing = if (mode == "fast") "auto" else "motorcycle"
        val opts = costingOptions(mode).let { o ->
            if (costing == "motorcycle") JsonObject(o + ("use_trails" to JsonPrimitive(0))) else o
        }
        return buildJsonObject {
            putJsonArray("locations") {
                for (w in wps) addJsonObject {
                    put("lat", Math.round(w.lat * 1e6) / 1e6)
                    put("lon", Math.round(w.lng * 1e6) / 1e6)
                    put("type", "break")
                    putJsonObject("search_filter") { put("min_road_class", "residential") }
                }
            }
            put("costing", costing)
            putJsonObject("costing_options") { put(costing, opts) }
            put("directions_type", "instructions")
            put("units", "kilometers")
            put("language", "en-US")
        }.toString()
    }

    /** True when the last route came from the road data on the phone (no rate limit, no signal needed). */
    @Volatile var lastWasOffline = false

    /**
     * Works out a route. Detours ([preferPhone]) use the New Zealand road data on the phone first:
     * instant and no signal needed. Everything else asks the online server first, and falls back
     * to the phone's road data when there's no connection.
     */
    fun post(body: String, preferPhone: Boolean = false): String {
        val onPhone = OfflineRouting.installed() != null
        if (onPhone && preferPhone) phone(body)?.let { return it }
        return try {
            postOnline(body).also { lastWasOffline = false }
        } catch (e: IOException) {
            if (onPhone && !preferPhone) phone(body)?.let { return it }
            throw e
        }
    }

    private fun phone(body: String): String? = runCatching { OfflineRouting.route(body) }
        .onSuccess { android.util.Log.i("MotoMaps", "route worked out on the phone (${it.length} bytes)"); lastWasOffline = true }
        .onFailure { android.util.Log.w("MotoMaps", "offline route failed: ${it.message}") }
        .getOrNull()

    private fun postOnline(body: String): String {
        val c = URL(SERVER + "route").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("User-Agent", "MotoMaps-Android")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            val msg = runCatching { Json.parseToJsonElement(text).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
            throw IOException(msg ?: "route server said $code")
        }
        return text
    }

    /** The same request, answered in the OSRM style, which is the one that carries lanes. */
    fun osrm(body: String): String {
        val o = Json.parseToJsonElement(body).jsonObject.toMutableMap()
        o["format"] = JsonPrimitive("osrm")
        return JsonObject(o).toString()
    }

    /** Lanes at each junction of an OSRM-style answer: where, and which lanes to use. */
    fun lanes(text: String): List<Pair<LatLng, List<Lane>>> {
        val out = ArrayList<Pair<LatLng, List<Lane>>>()
        val routes = Json.parseToJsonElement(text).jsonObject["routes"]?.jsonArray ?: return out
        for (leg in routes.firstOrNull()?.jsonObject?.get("legs")?.jsonArray ?: return out) {
            for (step in leg.jsonObject["steps"]?.jsonArray ?: continue) {
                for (x in step.jsonObject["intersections"]?.jsonArray ?: continue) {
                    val lanes = x.jsonObject["lanes"]?.jsonArray ?: continue
                    val loc = x.jsonObject["location"]?.jsonArray ?: continue
                    val list = lanes.map { l ->
                        val o = l.jsonObject
                        Lane(
                            dirs = o["indications"]?.jsonArray?.map { it.jsonPrimitive.content } ?: listOf("none"),
                            use = o["valid_indication"]?.jsonPrimitive?.contentOrNull?.takeIf { o["valid"]?.jsonPrimitive?.booleanOrNull == true },
                        )
                    }
                    out += LatLng(loc[1].jsonPrimitive.double, loc[0].jsonPrimitive.double) to list
                }
            }
        }
        return out
    }

    private val SKIP = setOf(0, 1, 2, 3, 7, 8)
    private fun isArrive(type: Int) = type in 4..6

    /** The useful parts of one /route answer. Maneuver indexes are into [points]. */
    class Trip(val points: List<LatLng>, val maneuvers: List<Maneuver>, val legStart: List<Int>, val length: Double, val time: Double)

    fun parseTrip(text: String): Trip {
        val trip = Json.parseToJsonElement(text).jsonObject["trip"]?.jsonObject
            ?: throw IOException("no route found")
        val legs = trip["legs"]!!.jsonArray
        val points = ArrayList<LatLng>()
        val maneuvers = ArrayList<Maneuver>()
        val legStart = ArrayList<Int>()
        legs.forEachIndexed { li, legEl ->
            val leg = legEl.jsonObject
            val shape = Polyline.decode(leg["shape"]!!.jsonPrimitive.content, 6)
            val offset = if (points.isEmpty()) 0 else points.size - 1
            legStart.add(offset)
            if (points.isEmpty()) points.addAll(shape) else points.addAll(shape.drop(1))
            val last = li == legs.size - 1
            for (mEl in leg["maneuvers"]?.jsonArray ?: JsonArray(emptyList())) {
                val m = mEl.jsonObject
                val type = m["type"]?.jsonPrimitive?.int ?: 0
                if (type in SKIP) continue
                if (isArrive(type) && !last) continue
                maneuvers.add(
                    Maneuver(
                        index = offset + (m["begin_shape_index"]?.jsonPrimitive?.int ?: 0),
                        type = type,
                        text = m["instruction"]?.jsonPrimitive?.content ?: "",
                        verbalPre = m["verbal_pre_transition_instruction"]?.jsonPrimitive?.contentOrNull,
                        verbalAlert = m["verbal_transition_alert_instruction"]?.jsonPrimitive?.contentOrNull,
                        street = m["street_names"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull,
                        exitCount = m["roundabout_exit_count"]?.jsonPrimitive?.intOrNull,
                    )
                )
            }
        }
        legStart.add(points.size - 1)
        val summary = trip["summary"]!!.jsonObject
        return Trip(points, maneuvers, legStart, summary["length"]!!.jsonPrimitive.double * 1000, summary["time"]!!.jsonPrimitive.double)
    }

    /** Turns a Valhalla /route answer into a NavRoute. */
    fun parse(text: String, ride: Ride, mode: String): NavRoute {
        val t = parseTrip(text)
        val stops = ride.wps.mapIndexed { i, w ->
            Stop(index = t.legStart.getOrElse(i) { t.points.size - 1 }, name = w.name ?: "Point ${i + 1}", night = w.night, fuel = w.fuel)
        }
        return NavRoute(
            rideId = ride.id,
            rideName = ride.name,
            shape = Polyline.encode(t.points, 6),
            maneuvers = t.maneuvers,
            stops = stops,
            distance = t.length,
            duration = t.time,
            builtAt = System.currentTimeMillis(),
            source = "valhalla",
            mode = mode,
        )
    }

    /**
     * A route that passes through points along a recorded or drawn line, in the
     * direction of travel, so the directions follow that line closely.
     * Only the first and last points are stops.
     */
    fun requestAlong(points: List<LatLng>, headings: List<Double>, strict: Boolean = true): String = buildJsonObject {
        putJsonArray("locations") {
            points.forEachIndexed { i, p ->
                addJsonObject {
                    put("lat", Math.round(p.lat * 1e6) / 1e6)
                    put("lon", Math.round(p.lng * 1e6) / 1e6)
                    put("type", if (i == 0 || i == points.size - 1) "break" else "through")
                    if (strict) {
                        put("heading", Math.round(headings[i]).toInt())
                        put("heading_tolerance", 60)
                    }
                }
            }
        }
        put("costing", "motorcycle")
        put("directions_type", "instructions")
        put("units", "kilometers")
        put("language", "en-US")
    }.toString()
}
