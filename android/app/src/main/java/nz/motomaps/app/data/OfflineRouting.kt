package nz.motomaps.app.data

import android.content.Context
import com.valhalla.valhalla.Valhalla
import com.valhalla.valhalla.config.ValhallaConfigFactory
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * New Zealand's road network on the phone, so routes and detours can be worked out with no signal.
 * The data is built from OpenStreetMap by .github/workflows/nz-routing.yml and downloaded once.
 */
object OfflineRouting {
    private const val INFO_URL = "https://github.com/philtrimmer-dot/motomaps/releases/download/nz-routing/nz-valhalla.json"

    @Serializable
    data class Info(val version: String, val built: String, val bytes: Long, val gzBytes: Long, val url: String)

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var dir: File
    private var engine: Valhalla? = null
    private val lock = Any()

    fun init(context: Context) {
        if (!::dir.isInitialized) {
            dir = File(context.applicationContext.filesDir, "routing").apply { mkdirs() }
            appContext = context.applicationContext
        }
    }
    private lateinit var appContext: Context

    private val tar get() = File(dir, "nz-valhalla.tar")
    private val infoFile get() = File(dir, "nz-valhalla.json")

    /** The road data on the phone, or null if it hasn't been downloaded. */
    fun installed(): Info? = if (::dir.isInitialized && tar.exists() && infoFile.exists())
        runCatching { json.decodeFromString(Info.serializer(), infoFile.readText()) }.getOrNull() else null

    /** What's on GitHub now (needs signal). */
    fun latest(): Info {
        val c = URL(INFO_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "MotoMaps-Android")
        c.instanceFollowRedirects = true
        val text = c.inputStream.bufferedReader().use { it.readText() }
        return json.decodeFromString(Info.serializer(), text)
    }

    /** Downloads and unpacks the road data. [progress] gets 0..1. Runs on the calling (background) thread. */
    fun download(info: Info, progress: (Float) -> Unit) {
        val part = File(dir, "nz-valhalla.tar.part")
        val c = URL(info.url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "MotoMaps-Android")
        c.instanceFollowRedirects = true
        var read = 0L
        val counting = object : java.io.FilterInputStream(c.inputStream) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) { read += n; if (info.gzBytes > 0) progress((read.toFloat() / info.gzBytes).coerceIn(0f, 1f)) }
                return n
            }
        }
        GZIPInputStream(counting, 1 shl 16).use { input -> part.outputStream().use { input.copyTo(it, 1 shl 16) } }
        if (info.bytes > 0 && part.length() != info.bytes) {
            part.delete()
            throw IllegalStateException("the download was incomplete")
        }
        synchronized(lock) {
            engine?.close(); engine = null
            if (!part.renameTo(tar)) { tar.delete(); check(part.renameTo(tar)) { "couldn't save the road data" } }
            infoFile.writeText(json.encodeToString(Info.serializer(), info))
        }
    }

    fun remove() = synchronized(lock) {
        engine?.close(); engine = null
        tar.delete(); infoFile.delete()
    }

    /**
     * Answers a Valhalla /route request (the same JSON the online server takes, including
     * format "osrm") on the phone. Throws if the road data isn't downloaded or the route fails.
     */
    fun route(body: String): String = synchronized(lock) {
        check(installed() != null) { "New Zealand road data isn't downloaded" }
        val e = engine ?: Valhalla(appContext, ValhallaConfigFactory.usingTileExtract(tar.absolutePath)).also { engine = it }
        e.routeRaw(body)
    }
}
