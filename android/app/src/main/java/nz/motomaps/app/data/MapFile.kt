package nz.motomaps.app.data

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import nz.motomaps.app.BuildConfig
import java.io.File

/**
 * The offline map of New Zealand: one file, downloaded once on wifi and kept
 * in the app's own storage. The map reads it straight from the phone.
 */
class MapFile(private val context: Context) {
    private val dir: File get() = context.getExternalFilesDir(null) ?: context.filesDir
    val file: File get() = File(dir, "nz.pmtiles")
    private val partName = "nz-download.pmtiles"
    private val part: File get() = File(dir, partName)
    private val prefs = context.getSharedPreferences("map", Context.MODE_PRIVATE)
    private val dm = context.getSystemService(DownloadManager::class.java)

    val ready: Boolean get() = file.exists() && file.length() > 1_000_000

    /** The map source for MapLibre: the phone's copy, or the same file online until it's downloaded. */
    val sourceUrl: String get() = if (ready) "pmtiles://file://${file.absolutePath}" else "pmtiles://${BuildConfig.NZ_MAP_URL}"

    data class Status(val running: Boolean, val done: Long, val total: Long, val failed: Boolean, val paused: Boolean)

    fun start(allowMobileData: Boolean) {
        cancel()
        part.delete()
        val req = DownloadManager.Request(Uri.parse(BuildConfig.NZ_MAP_URL))
            .setTitle("MotoMaps offline map of New Zealand")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, null, partName)
            .setAllowedOverMetered(allowMobileData)
            .setAllowedOverRoaming(false)
        prefs.edit().putLong("id", dm.enqueue(req)).apply()
    }

    fun cancel() {
        val id = prefs.getLong("id", -1)
        if (id >= 0) dm.remove(id)
        prefs.edit().remove("id").apply()
    }

    fun delete() {
        cancel()
        file.delete()
        part.delete()
    }

    /** Checks the download, and puts the file in place once it has finished. */
    fun poll(): Status? {
        val id = prefs.getLong("id", -1)
        if (id < 0) return null
        dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (!c.moveToFirst()) { prefs.edit().remove("id").apply(); return null }
            val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            return when (st) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    if (part.exists()) { file.delete(); part.renameTo(file) }
                    prefs.edit().remove("id").apply()
                    null
                }
                DownloadManager.STATUS_FAILED -> {
                    prefs.edit().remove("id").apply()
                    Status(false, done, total, failed = true, paused = false)
                }
                DownloadManager.STATUS_PAUSED -> Status(true, done, total, failed = false, paused = true)
                else -> Status(true, done, total, failed = false, paused = false)
            }
        }
    }

}
