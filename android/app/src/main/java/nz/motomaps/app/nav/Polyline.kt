package nz.motomaps.app.nav

import kotlin.math.roundToLong

/** Google encoded polylines. Valhalla uses precision 6, MotoMaps saved rides precision 5. */
object Polyline {
    fun decode(str: String, precision: Int = 6): List<LatLng> {
        val f = Math.pow(10.0, precision.toDouble())
        val out = ArrayList<LatLng>(str.length / 4)
        var i = 0
        var lat = 0L
        var lng = 0L
        while (i < str.length) {
            var result = 0L
            var shift = 0
            var b: Int
            do {
                b = str[i++].code - 63
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
            } while (b >= 0x20 && i < str.length)
            lat += if (result and 1L != 0L) (result shr 1).inv() else result shr 1
            if (i >= str.length) break
            result = 0L
            shift = 0
            do {
                b = str[i++].code - 63
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
            } while (b >= 0x20 && i < str.length)
            lng += if (result and 1L != 0L) (result shr 1).inv() else result shr 1
            out.add(LatLng(lat / f, lng / f))
        }
        return out
    }

    fun encode(points: List<LatLng>, precision: Int = 6): String {
        val f = Math.pow(10.0, precision.toDouble())
        val sb = StringBuilder()
        var pLat = 0L
        var pLng = 0L
        fun put(v: Long) {
            var x = if (v < 0) (v shl 1).inv() else v shl 1
            while (x >= 0x20) {
                sb.append(((0x20 or (x and 0x1f).toInt()) + 63).toChar())
                x = x shr 5
            }
            sb.append((x + 63).toInt().toChar())
        }
        for (p in points) {
            val la = (p.lat * f).roundToLong()
            val lo = (p.lng * f).roundToLong()
            put(la - pLat)
            put(lo - pLng)
            pLat = la
            pLng = lo
        }
        return sb.toString()
    }
}
