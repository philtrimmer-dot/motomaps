package nz.motomaps.app

import kotlin.math.roundToInt

/** Kilometres everywhere, like the website. */
object Format {
    fun distance(m: Double): String = when {
        m < 50 -> "now"
        m < 1000 -> "${((m / 10).roundToInt() * 10)} m"
        m < 10_000 -> String.format("%.1f km", m / 1000)
        else -> "${(m / 1000).roundToInt()} km"
    }

    fun spokenDistance(m: Double): String = when {
        m < 1000 -> "${((m / 50).roundToInt() * 50)} metres"
        else -> {
            val km = (m / 100).roundToInt() / 10.0
            if (km == 1.0) "1 kilometre" else if (km % 1.0 == 0.0) "${km.toInt()} kilometres" else "$km kilometres"
        }
    }

    fun duration(s: Double): String {
        val min = (s / 60).roundToInt()
        return if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
    }

    fun speed(ms: Double?): String = ms?.let { "${(it * 3.6).roundToInt()}" } ?: "–"

    fun bytes(b: Long): String = if (b >= 1_000_000_000) String.format("%.1f GB", b / 1e9) else "${(b / 1e6).roundToInt()} MB"
}
