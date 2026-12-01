package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.VinIdentity
import org.json.JSONObject
import java.net.URL
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.net.ssl.HttpsURLConnection

data class VinVehicleDetails(val make: String, val model: String, val year: String,
    val message: String = "Datos de vPIC recibidos. Revisa la ficha antes de usarlos.")

/** Called only after the user explicitly requests the public VIN lookup. */
object VinVehicleLookup {
    fun lookup(vin: String): VinVehicleDetails {
        val valid = requireNotNull(VinIdentity.normalize(vin)) { "VIN no válido" }
        val connection = URL("https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValuesExtended/" + valid + "?format=json")
            .openConnection() as HttpsURLConnection
        connection.connectTimeout = 12_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = false
        try {
            check(connection.responseCode == 200) { "vPIC no está disponible. Puedes completar la ficha a mano." }
            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= 512_000) { "Respuesta de VIN demasiado grande" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return decodeResponse(bytes.toString(Charsets.UTF_8))
        } catch (error: IOException) {
            throw IllegalStateException("No se pudo consultar vPIC. Comprueba internet o completa la ficha a mano.", error)
        } finally { connection.disconnect() }
    }

    internal fun decodeResponse(body: String): VinVehicleDetails {
        val result = runCatching { JSONObject(body).getJSONArray("Results").getJSONObject(0) }
            .getOrElse { throw IllegalStateException("vPIC no ha devuelto una ficha válida. Puedes completarla a mano.", it) }
        fun field(name: String) = result.optString(name).trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }.orEmpty().take(80)
        val complete = field("ErrorCode") == "0"
        val make = field("Make")
        // vPIC decoding errors can assign a misleading year to European VINs.
        val model = if (complete) field("Model") else ""
        val year = if (complete) field("ModelYear").takeIf { it.matches(Regex("[0-9]{4}")) }.orEmpty() else ""
        check(make.isNotBlank() || model.isNotBlank()) { "vPIC no identifica este vehículo. Puedes completar la ficha a mano." }
        val message = if (!complete || model.isBlank() || year.isBlank())
            "Resultado parcial de vPIC. No confirma el modelo ni el año de un vehículo europeo; completa los datos que falten a mano."
        else "Datos de vPIC recibidos. Revisa marca, modelo y año; no confirman compatibilidad electrónica."
        return VinVehicleDetails(make, model, year, message)
    }
}
