package nz.motomaps.app.data

import nz.motomaps.app.nav.LatLng
import nz.motomaps.app.nav.Polyline
import org.w3c.dom.Element
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Reads a GPX file, such as one from Export GPX on the MotoMaps website. */
object Gpx {
    fun parse(input: InputStream, fallbackName: String, id: String): Ride {
        val f = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }
        val doc = f.newDocumentBuilder().parse(input)
        fun els(tag: String) = doc.getElementsByTagName(tag).let { nl -> (0 until nl.length).map { nl.item(it) as Element } }
        fun Element.child(tag: String) = getElementsByTagName(tag).item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
        fun Element.ll() = LatLng(getAttribute("lat").toDouble(), getAttribute("lon").toDouble())

        val rte = els("rtept")
        val wpt = els("wpt")
        val via = (if (rte.size >= 2) rte else wpt).map {
            val p = it.ll()
            Waypoint(p.lat, p.lng, it.child("name"), night = it.child("type") == "overnight")
        }
        val track = els("trkpt").map { it.ll() }
        val name = els("metadata").firstOrNull()?.child("name")
            ?: els("rte").firstOrNull()?.child("name")
            ?: els("trk").firstOrNull()?.child("name")
            ?: fallbackName
        val wps = when {
            via.size >= 2 -> via
            track.size >= 2 -> listOf(track.first(), track.last()).mapIndexed { i, p ->
                Waypoint(p.lat, p.lng, if (i == 0) "Start" else "Finish")
            }
            else -> throw IllegalArgumentException("That GPX file has no route or track in it.")
        }
        return Ride(
            id = id,
            name = name,
            wps = wps,
            mode = null,
            track = if (track.size >= 2) Polyline.encode(track, 6) else null,
            saved = System.currentTimeMillis(),
            from = "gpx",
        )
    }
}
