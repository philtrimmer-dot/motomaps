package nz.motomaps.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import nz.motomaps.app.BuildConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * "New version available": each build is published on GitHub with a small
 * version.json next to the app file. Test builds look at the test release,
 * the finished app at the live release.
 */
object Updater {
    private const val BASE = "https://github.com/philtrimmer-dot/motomaps/releases/download/"

    @Serializable
    data class Version(val versionCode: Int, val versionName: String, val apk: String)

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 30_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MotoMaps-Android")
        }

    /** The newer version on GitHub, or null when this is the latest (or there's no signal). */
    suspend fun check(): Version? = withContext(Dispatchers.IO) {
        runCatching {
            val c = open(BASE + BuildConfig.UPDATE_TAG + "/version.json")
            if (c.responseCode != 200) return@runCatching null
            val v = Ride.json.decodeFromString(Version.serializer(), c.inputStream.bufferedReader().use { it.readText() })
            v.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
        }.getOrNull()
    }

    /** Downloads the new app file, reporting progress 0..1. */
    suspend fun download(context: Context, v: Version, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = File(dir, "MotoMaps-${v.versionName}.apk")
        val c = open(v.apk)
        if (c.responseCode != 200) throw IllegalStateException("download said ${c.responseCode}")
        val total = c.contentLengthLong.takeIf { it > 0 }
        c.inputStream.use { inp ->
            f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n
                    total?.let { t -> withContext(Dispatchers.Main) { progress((done.toFloat() / t).coerceIn(0f, 1f)) } }
                }
            }
        }
        f
    }

    /** Needs "Install unknown apps" allowed for MotoMaps once; Android asks before installing. */
    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun openInstallSetting(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
