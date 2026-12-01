package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import com.ingenierosweb.jumper.BuildConfig
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Only user-visible OSM tiles; no prefetch, route service, cookies or uploaded GPS. */
internal class MapTileCache(context: Context) {
    private val directory = File(context.cacheDir, "osm-tiles-v1").apply { mkdirs() }
    fun response(uri: Uri): WebResourceResponse {
        if (!allowed(uri)) return blocked()
        val key = uri.path!!.removePrefix("/").replace('/', '_')
        return synchronized(lock) {
            val image = File(directory, key)
            val metadata = File(directory, "$key.json")
            val info = runCatching { JSONObject(metadata.readText()) }.getOrDefault(JSONObject())
            val now = System.currentTimeMillis()
            var bytes = if (image.isFile) image.readBytes() else null
            if (bytes == null || info.optLong("fresh_until") < now) {
                val connection = URL(uri.toString()).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 6000; connection.readTimeout = 6000
                    connection.instanceFollowRedirects = false
                    connection.setRequestProperty("User-Agent", "CarDayLog/" + BuildConfig.VERSION_NAME + " (" + BuildConfig.APPLICATION_ID + ")")
                    connection.setRequestProperty("Referer", "https://appassets.androidplatform.net/")
                    if (bytes != null) {
                        info.optString("etag").takeIf { it.isNotBlank() }?.let { connection.setRequestProperty("If-None-Match", it) }
                        info.optString("modified").takeIf { it.isNotBlank() }?.let { connection.setRequestProperty("If-Modified-Since", it) }
                    }
                    val status = connection.responseCode
                    if (status == 200 && connection.contentType?.startsWith("image/png") == true) {
                        val downloaded = connection.inputStream.use { LimitedInput(it, 1024L * 1024 + 1).readBytes() }
                        if (downloaded.size <= 1024 * 1024) {
                            bytes = downloaded
                            val controls = connection.getHeaderField("Cache-Control").orEmpty()
                            if (controls.contains("no-store", ignoreCase = true)) { image.delete(); metadata.delete() } else {
                                File(directory, "$key.new").apply { writeBytes(downloaded); renameTo(image) }
                                saveHeaders(metadata, connection, info, now)
                            }
                        }
                    } else if (status == HttpURLConnection.HTTP_NOT_MODIFIED && bytes != null) {
                        saveHeaders(metadata, connection, info, now)
                    }
                } catch (_: java.io.IOException) {
                    // Last viewed tiles remain useful while offline; the trace is always local.
                } finally { connection.disconnect() }
            }
            if (image.isFile) image.setLastModified(now)
            trim()
            bytes?.let { WebResourceResponse("image/png", null, 200, "OK", emptyMap(), ByteArrayInputStream(it)) } ?: blocked()
        }
    }
    private fun saveHeaders(file: File, connection: HttpURLConnection, previous: JSONObject, now: Long) {
        val controls = connection.getHeaderField("Cache-Control") ?: previous.optString("cache_control")
        val maxAge = Regex("""(?:^|,)\s*max-age=(\d+)""", RegexOption.IGNORE_CASE).find(controls)?.groupValues?.get(1)?.toLongOrNull()
        val expires = connection.getHeaderFieldDate("Expires", -1)
        val age = connection.getHeaderFieldLong("Age", 0).coerceAtLeast(0)
        val ttl = when {
            controls.contains("no-cache", ignoreCase = true) -> 0L
            maxAge != null -> (maxAge - age).coerceAtLeast(0).coerceAtMost(365L * 86400) * 1000
            expires >= 0 -> (expires - now).coerceAtLeast(0)
            else -> 7L * 86400 * 1000
        }
        val json = JSONObject().put("fresh_until", now + ttl).put("cache_control", controls)
            .put("etag", connection.getHeaderField("ETag") ?: previous.optString("etag"))
            .put("modified", connection.getHeaderField("Last-Modified") ?: previous.optString("modified"))
        file.writeText(json.toString())
    }
    private fun trim() {
        val files = directory.listFiles().orEmpty().filter { it.extension == "png" }.sortedBy { it.lastModified() }
        var size = files.sumOf { it.length() }
        for (file in files) {
            if (size <= 32L * 1024 * 1024) break
            size -= file.length(); file.delete(); File(directory, file.name + ".json").delete()
        }
    }
    companion object {
        private val lock = Any()
        fun allowed(uri: Uri): Boolean {
            if (uri.scheme != "https" || uri.encodedAuthority != "tile.openstreetmap.org" || uri.port != -1 || uri.query != null || uri.fragment != null) return false
            val match = Regex("""/(\d{1,2})/(\d+)/(\d+)\.png""").matchEntire(uri.path.orEmpty()) ?: return false
            val z = match.groupValues[1].toIntOrNull() ?: return false
            val x = match.groupValues[2].toLongOrNull() ?: return false
            val y = match.groupValues[3].toLongOrNull() ?: return false
            return z in 0..19 && x in 0 until (1L shl z) && y in 0 until (1L shl z)
        }
        fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(byteArrayOf()))
    }
}
