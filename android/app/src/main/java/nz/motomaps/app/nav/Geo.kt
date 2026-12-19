package nz.motomaps.app.nav

import kotlin.math.*

/** A point on the earth in degrees. */
data class LatLng(val lat: Double, val lng: Double)

object Geo {
    const val R = 6_371_008.8

    fun distance(a: LatLng, b: LatLng): Double = distance(a.lat, a.lng, b.lat, b.lng)

    fun distance(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lng2 - lng1)
        val h = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * R * asin(min(1.0, sqrt(h)))
    }

    /** Compass bearing from a to b, 0..360. */
    fun bearing(a: LatLng, b: LatLng): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dl = Math.toRadians(b.lng - a.lng)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /**
     * Closest point to p on the segment a-b, using a flat projection around p
     * (accurate to well under a metre at the distances navigation cares about).
     * Returns the fraction t along a-b (0..1) and the distance in metres.
     */
    fun projectOnSegment(p: LatLng, a: LatLng, b: LatLng): Pair<Double, Double> {
        val k = cos(Math.toRadians(p.lat))
        val ax = (a.lng - p.lng) * k
        val ay = a.lat - p.lat
        val bx = (b.lng - p.lng) * k
        val by = b.lat - p.lat
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val cx = ax + t * dx
        val cy = ay + t * dy
        val deg = sqrt(cx * cx + cy * cy)
        return t to Math.toRadians(deg) * R
    }

    fun interpolate(a: LatLng, b: LatLng, t: Double) = LatLng(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)
}
