package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.CloudArchivePolicy
import com.ingenierosweb.jumper.BuildConfig
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class VehicleProfileUnavailable : IOException()

internal class CloudArchiveFailure(val safeMessage: String) : IOException(safeMessage)

internal class CloudArchiveHttp {
    @Volatile private var connection: HttpsURLConnection? = null

    fun cancel() { connection?.disconnect() }

    fun upload(settings: CloudArchiveSettings, request: JSONObject): Long {
        val response = post(settings.endpoint, "/v1/chunks", settings.token, request)
        if (response.opt("duplicate") !is Boolean || response.opt("next_offset") !is Number)
            throw CloudArchiveFailure("Confirmación del servidor no válida. Se conserva el pendiente.")
        val value = response.get("next_offset") as Number
        if (value is Double || value is Float) throw CloudArchiveFailure("Confirmación del servidor no válida")
        return value.toLong()
    }

    fun activate(endpoint: String, grant: String, producer: String, hash: String): JSONObject = post(endpoint, "/v1/activate", grant,
        JSONObject().put("producer_id", producer).put("credential_sha256", hash))

    fun vehicleProfile(token: String, vin: String): JSONObject = post(CloudArchiveActivation.ENDPOINT,
        "/v1/vehicle-profile", token, JSONObject().put("vin", vin), maxResponseBytes = 256 * 1024)

    fun identityProfile(token: String, protocol: com.ingenierosweb.jumper.domain.ObdProtocol): com.ingenierosweb.jumper.domain.ProfileVinLookup {
        val plan = post(CloudArchiveActivation.ENDPOINT, "/v1/vehicle-profile", token,
            JSONObject().put("identity_protocol", protocol.name))
        require(plan.opt("schema_version") == 1 && plan.opt("protocol") == protocol.name)
        val reads = plan.getJSONArray("reference_reads")
        require(reads.length() in 1..2)
        return com.ingenierosweb.jumper.domain.ProfileVinLookup(plan.getString("expected_vin"), plan.getString("engine"),
            plan.getString("reference"), List(reads.length()) { reads.getString(it) }, plan.getString("can_parameters"),
            plan.getString("request_id"), plan.getString("response_id"), plan.getString("tx_address"),
            plan.getString("rx_address"), plan.getString("vin_read"))
    }

    fun link(path: String, token: String, request: JSONObject): JSONObject =
        post(CloudArchiveActivation.ENDPOINT, "/v1/device-link/$path", token, request, deviceLink = true)

    private fun post(base: String, path: String, token: String, request: JSONObject, deviceLink: Boolean = false, maxResponseBytes: Int = 8192): JSONObject {
        val endpoint = CloudArchivePolicy.endpoint(base)
        val bytes = request.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= 384 * 1024) { "Bloque demasiado grande" }
        val current = URL(endpoint + path).openConnection() as HttpsURLConnection
        connection = current
        // HttpsURLConnection has no writeTimeout. A finite whole-request guard also interrupts stalled writes.
        val deadline = deadlines.schedule({ current.disconnect() }, 45, TimeUnit.SECONDS)
        try {
            current.requestMethod = "POST"
            current.instanceFollowRedirects = false
            current.useCaches = false
            current.connectTimeout = 10_000
            current.readTimeout = 15_000
            current.doOutput = true
            current.setFixedLengthStreamingMode(bytes.size)
            current.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            current.setRequestProperty("Accept", "application/json")
            current.setRequestProperty("User-Agent", "CarDayLog/${BuildConfig.VERSION_NAME} (com.ingenierosweb.jumper; Android)")
            if (token.isNotEmpty()) current.setRequestProperty("Authorization", "Bearer $token")
            current.outputStream.use { it.write(bytes) }
            val status = current.responseCode
            if (path == "/v1/vehicle-profile" && status == 404) throw VehicleProfileUnavailable()
            if (deviceLink && status !in setOf(200, 201)) throw AccountLinkHttpError(status)
            if (status != 200 && status != 201) throw CloudArchiveFailure(when (status) {
                401, 403 -> "El servidor no acepta la credencial. Revisa el token."
                409 -> "El servidor detectó un conflicto de archivo. Se conserva el bloque pendiente."
                413 -> "El servidor rechazó el tamaño del bloque. Se conserva el pendiente."
                429 -> "El servidor pide esperar. Se reintentará más tarde."
                in 300..399 -> "El servidor redirige la petición. Revisa la URL HTTPS."
                in 500..599 -> "El servidor no está disponible. Se conserva el pendiente."
                else -> "El servidor rechazó el envío (HTTP $status). Se conserva el pendiente."
            })
            val response = current.inputStream.use { input ->
                val buffer = ByteArray(maxResponseBytes + 1)
                var total = 0
                while (total < buffer.size) {
                    val read = input.read(buffer, total, buffer.size - total)
                    if (read < 0) break
                    total += read
                }
                if (total > maxResponseBytes) throw CloudArchiveFailure("Respuesta del servidor demasiado grande")
                JSONObject(String(buffer, 0, total, Charsets.UTF_8))
            }
            return response
        } finally { deadline.cancel(false); current.disconnect(); if (connection === current) connection = null }
    }
    companion object {
        private val deadlines by lazy { ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "archive-request-deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true; setKeepAliveTime(60, TimeUnit.SECONDS); allowCoreThreadTimeOut(true) } }
    }
}
