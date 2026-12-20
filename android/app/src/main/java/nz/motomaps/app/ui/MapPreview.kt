package nz.motomaps.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nz.motomaps.app.BuildConfig
import nz.motomaps.app.nav.LatLng
import nz.motomaps.app.nav.Polyline
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * A small picture of a ride's line on the Mapbox Streets map, like the
 * previews on the website. Fetched once with signal and kept on the phone.
 */
object MapPreviews {
    private val memory = HashMap<String, Bitmap>()

    private fun thin(line: List<LatLng>, max: Int): List<LatLng> {
        if (line.size <= max) return line
        val step = (line.size + max - 1) / max
        return line.filterIndexed { i, _ -> i % step == 0 || i == line.size - 1 }
    }

    fun url(line: List<LatLng>, colour: String): String {
        val pts = thin(line, 180)
        val path = URLEncoder.encode(Polyline.encode(pts, 5), "UTF-8")
        val a = pts.first(); val b = pts.last()
        val pins = "pin-s+3ec46d(${"%.5f".format(a.lng)},${"%.5f".format(a.lat)}),pin-s+e5484d(${"%.5f".format(b.lng)},${"%.5f".format(b.lat)})"
        return "https://api.mapbox.com/styles/v1/mapbox/streets-v12/static/" +
            "path-5+ffffff-0.9($path),path-3+$colour-1($path),$pins/auto/640x240@2x" +
            "?padding=28&logo=false&attribution=false&access_token=${BuildConfig.MAPBOX_TOKEN}"
    }

    suspend fun get(context: Context, key: String, line: List<LatLng>, colour: String): Bitmap? {
        if (line.size < 2) return null
        val name = key.replace(Regex("[^A-Za-z0-9_-]"), "_") + "-" + (Polyline.encode(thin(line, 180), 5).hashCode() xor colour.hashCode()).toUInt()
        memory[name]?.let { return it }
        return withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "previews").apply { mkdirs() }
            val f = File(dir, "$name.png")
            if (!f.exists()) runCatching {
                val c = URL(url(line, colour)).openConnection() as HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 20_000
                if (c.responseCode == 200) c.inputStream.use { inp -> f.outputStream().use { inp.copyTo(it) } }
            }
            f.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }?.also { memory[name] = it }
        }
    }
}

@Composable
fun MapPreview(key: String, line: List<LatLng>, colour: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bmp by produceState<Bitmap?>(null, key, line) { value = MapPreviews.get(context, key, line, colour) }
    Box(modifier.background(Mm.line)) {
        bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
    }
}
