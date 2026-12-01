package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.CloudArchivePolicy
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal class RemoteControlHttpFailure(val status: Int) : IOException("Control HTTP $status")
internal class RemoteControlHttp {
    fun post(settings: CloudArchiveSettings, path: String, body: JSONObject): JSONObject {
        require(path.matches(Regex("/v1/control/(claim|commands/[0-9a-f-]{36}/(start|heartbeat|result))")))
        val bytes = body.toString().toByteArray()
        require(bytes.size <= 24 * 1024)
        val link = URL(CloudArchivePolicy.endpoint(settings.endpoint) + path).openConnection() as HttpsURLConnection
        try {
            link.instanceFollowRedirects = false
            link.connectTimeout = 5000; link.readTimeout = 5000
            link.requestMethod = "POST"; link.doOutput = true
            link.setFixedLengthStreamingMode(bytes.size)
            link.setRequestProperty("Content-Type", "application/json")
            link.setRequestProperty("Authorization", "Bearer ${settings.token}")
            link.setRequestProperty("Cache-Control", "no-store")
            link.setRequestProperty("User-Agent", "CarDayLog-Remote-Control/1 (${com.ingenierosweb.jumper.BuildConfig.VERSION_NAME}; Android)")
            link.outputStream.use { it.write(bytes) }
            if (link.responseCode != 200) throw RemoteControlHttpFailure(link.responseCode)
            val response = link.inputStream.use { input ->
                val buffer = ByteArray(24 * 1024 + 1)
                var count = 0
                while (count < buffer.size) {
                    val size = input.read(buffer, count, buffer.size-count)
                    if (size < 0) break
                    count += size
                }
                require(count <= 24 * 1024)
                buffer.copyOf(count)
            }
            return JSONObject(String(response, Charsets.UTF_8))
        } finally { link.disconnect() }
    }
}
