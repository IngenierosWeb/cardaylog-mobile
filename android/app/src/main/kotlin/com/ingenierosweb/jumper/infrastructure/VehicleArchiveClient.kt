package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.os.SystemClock
import com.ingenierosweb.jumper.BuildConfig
import com.ingenierosweb.jumper.application.CloudArchivePolicy
import com.ingenierosweb.jumper.application.VehicleDocumentCategory
import com.ingenierosweb.jumper.application.VehicleDocumentDetails
import com.ingenierosweb.jumper.application.isVehicleDocumentDate
import com.ingenierosweb.jumper.domain.Vehicle
import com.ingenierosweb.jumper.domain.VinIdentity
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal data class RemoteVehicleDocument(
    val streamId: String,
    val producerId: String,
    val vehicleId: String,
    val vehicleVin: String?,
    val path: String,
    val generation: String,
    val mode: String,
    val size: Long,
    val verified: Boolean,
    val importedFromPc: Boolean,
    val updatedAt: String,
    val originalName: String,
    val mimeType: String,
    val details: VehicleDocumentDetails,
) {
    val key: String = cloudHash("$streamId\u0000$generation".toByteArray())
    val downloadable: Boolean get() = mode == "snapshot" && verified && DOCUMENT_SHA256.matches(generation) && size >= 0L

    fun matches(vehicle: Vehicle): Boolean = matchesVehicle(vehicle, vehicleId, vehicleVin)

    fun manifest(): JSONObject = JSONObject().put("id", streamId).put("producer_id", producerId).put("vehicle_id", vehicleId)
        .put("path", path).put("generation", generation).put("mode", mode).put("size_bytes", size)
        .put("snapshot_verified", verified).put("updated_at", updatedAt)
        .put("metadata", JSONObject().put("vehicle", JSONObject().put("vin", vehicleVin))
            .put("source", PC_IMPORT_SOURCE.takeIf { importedFromPc })
            .put("document", JSONObject().put("title", details.title).put("date", details.date).put("category", details.category.name)
                .put("original_name", originalName).put("mime_type", mimeType)))

    companion object {
        fun fromServer(row: JSONObject): RemoteVehicleDocument {
            val metadata = row.optJSONObject("metadata")
            val document = metadata?.optJSONObject("document")
            val path = documentText(row.getString("path"), 1024)
            val originalName = documentOriginalName(document?.optString("original_name").orEmpty().ifBlank { path })
            val streamId = row.getString("id")
            if (!STREAM_ID.matches(streamId)) throw invalidIndex()
            return RemoteVehicleDocument(streamId, row.getString("producer_id"), row.getString("vehicle_id"), readVin(row), path,
                row.getString("generation").takeIf { it.length in 1..128 } ?: throw invalidIndex(), row.getString("mode"),
                row.exactLong("size_bytes").takeIf { it >= 0 } ?: throw invalidIndex(),
                row.opt("snapshot_verified") == true, metadata?.opt("source") == PC_IMPORT_SOURCE,
                documentText(row.optString("updated_at"), 40), originalName,
                documentMimeType(document?.optString("mime_type"), originalName),
                VehicleDocumentDetails(documentText(document?.optString("title").orEmpty(), 160).ifBlank { originalName },
                    document?.optString("date")?.takeIf(::isVehicleDocumentDate).orEmpty(),
                    VehicleDocumentCategory.entries.firstOrNull { it.name == document?.optString("category") } ?: VehicleDocumentCategory.OTHER))
        }

        fun readVin(row: JSONObject): String? = row.optJSONObject("metadata")?.optJSONObject("vehicle")
            ?.optString("vin")?.let(VinIdentity::normalize)
    }
}

internal data class VehicleArchivePage(val documents: List<RemoteVehicleDocument>, val nextCursor: Long?)
internal data class VehicleArchiveIndex(val scope: String, val personalProducer: String?, val documents: List<RemoteVehicleDocument>)

internal fun downloadableVehicleSnapshots(documents: List<RemoteVehicleDocument>): List<RemoteVehicleDocument> =
    documents.filter { it.downloadable && it.size <= MAX_VEHICLE_DOCUMENT_BYTES }.distinctBy { it.key }

internal suspend fun downloadVehicleSnapshots(
    documents: List<RemoteVehicleDocument>,
    download: suspend (RemoteVehicleDocument) -> DownloadedVehicleDocument,
    onProgress: (Int, Int, DownloadedVehicleDocument) -> Unit,
) {
    val snapshots = downloadableVehicleSnapshots(documents)
    snapshots.forEachIndexed { index, document ->
        val saved = download(document)
        onProgress(index + 1, snapshots.size, saved)
    }
}

internal class VehicleArchiveClient(context: Context, private val store: VehicleDocumentStore) {
    private val settingsStore = CloudArchiveSettingsStore(context)
    @Volatile private var connection: HttpsURLConnection? = null

    fun cancel() { connection?.disconnect() }

    fun currentScope(): String? = access()?.scope

    fun confirmedDocumentIds(vehicle: Vehicle, documents: List<LocalVehicleDocument>): Set<String> {
        if (documents.isEmpty()) return emptySet()
        val access = access() ?: return emptySet()
        val producer = personalProducer() ?: return emptySet()
        val queue = File(settingsStore.directory, "queue")
        val marker = File(queue, "destination.json")
        fun sameDestination(): Boolean = runCatching {
            cloudReadCommitted(marker).let { it.optString("endpoint") == access.endpoint && it.optString("credential_fingerprint") == access.credentialHash }
        }.getOrDefault(false)
        if (!sameDestination()) return emptySet()
        val engine = CloudArchiveEngine(queue, producer) { error("La consulta de confirmaciones es de solo lectura") }
        val confirmed = documents.filter { engine.confirmedBytes(it.archiveSource(vehicle.id)) == it.size }.mapTo(mutableSetOf()) { it.sha256 }
        return if (sameDestination() && currentScope() == access.scope) confirmed else emptySet()
    }

    fun list(vehicle: Vehicle, checkActive: () -> Unit): VehicleArchiveIndex {
        val access = requireAccess()
        val documents = linkedMapOf<String, RemoteVehicleDocument>()
        var after = 0L
        do {
            checkActive()
            val page = open(access, "/v1/streams?limit=$PAGE_SIZE&after=$after", "application/json").use { response ->
                parsePage(readIndex(response, checkActive), vehicle, after)
            }
            page.documents.forEach { documents[it.key] = it }
            after = page.nextCursor ?: break
        } while (true)
        checkActive()
        ensureScope(access.scope)
        return VehicleArchiveIndex(access.scope, personalProducer(), documents.values.toList().asReversed())
    }

    fun download(vehicle: Vehicle, scope: String, document: RemoteVehicleDocument, checkActive: () -> Unit): DownloadedVehicleDocument {
        if (!STREAM_ID.matches(document.streamId)) throw invalidIndex()
        val access = requireAccess()
        if (access.scope != scope) changedConfiguration()
        val deadline = SystemClock.elapsedRealtime() + 300_000L
        val checkTransfer = {
            checkActive()
            if (SystemClock.elapsedRealtime() > deadline) throw CloudArchiveFailure("La descarga tardó demasiado. Puedes volver a intentarlo.")
        }
        val downloaded = store.saveDownload(vehicle, scope, document, checkTransfer) {
            checkTransfer()
            open(access, "/v1/streams/${document.streamId}/content", "application/octet-stream", document.size)
        }
        ensureScope(scope)
        return downloaded
    }

    fun ensureScope(scope: String) {
        if (currentScope() != scope) changedConfiguration()
    }

    private fun open(access: Access, path: String, accept: String, expectedSize: Long? = null): InputStream {
        val current = URI(access.endpoint + path).toURL().openConnection() as HttpsURLConnection
        connection = current
        try {
            current.requestMethod = "GET"
            current.instanceFollowRedirects = false
            current.useCaches = false
            current.connectTimeout = 10_000
            current.readTimeout = 15_000
            current.setRequestProperty("Accept", accept)
            current.setRequestProperty("Accept-Encoding", "identity")
            current.setRequestProperty("Authorization", "Bearer ${access.credential}")
            current.setRequestProperty("User-Agent", "CarDayLog/${BuildConfig.VERSION_NAME} (com.ingenierosweb.jumper; Android)")
            val status = current.responseCode
            if (status != 200) throw CloudArchiveFailure(when (status) {
                401 -> "El servidor no acepta la credencial guardada. Revisa el archivo privado en Ajustes."
                403 -> "Este móvil no tiene permiso de lectura del archivo privado."
                404 -> "El archivo ya no está accesible. Actualiza la lista del servidor."
                429 -> "El servidor pide esperar. Vuelve a intentarlo en unos minutos."
                else -> "El servidor no pudo atender la consulta del archivo privado."
            })
            val length = current.contentLengthLong
            if (expectedSize != null && length >= 0 && length != expectedSize) {
                throw CloudArchiveFailure("El tamaño de la descarga no coincide. Actualiza la lista del servidor.")
            }
            return object : FilterInputStream(current.inputStream) {
                override fun close() {
                    try { super.close() } finally { release(current) }
                }
            }
        } catch (error: Exception) {
            release(current)
            throw error
        }
    }

    private fun release(current: HttpsURLConnection) {
        current.disconnect()
        if (connection === current) connection = null
    }

    fun personalProducer(): String? = runCatching {
        cloudReadCommitted(File(settingsStore.directory, "producer.json")).optString("id").takeIf(STREAM_ID::matches)
    }.getOrNull()

    private fun requireAccess(): Access = access() ?: throw CloudArchiveFailure("Para consultar el servidor, configura primero el archivo privado en Ajustes.")

    private fun access(): Access? = try {
        val current = settingsStore.load()
        if (current.endpoint.isBlank() || current.token.isBlank()) null else Access(CloudArchivePolicy.endpoint(current.endpoint), current.token)
    } catch (_: Exception) {
        throw CloudArchiveFailure("No se pudo abrir la configuración cifrada del archivo privado.")
    }

    private class Access(val endpoint: String, val credential: String) {
        val credentialHash = cloudHash(credential.toByteArray())
        val scope = cloudHash("$endpoint\u0000$credentialHash".toByteArray())
    }

    companion object {
        private const val PAGE_SIZE = 128
        private const val MAX_INDEX_BYTES = 4 * 1024 * 1024

        fun parsePage(json: JSONObject, vehicle: Vehicle, after: Long): VehicleArchivePage = try {
            val rows = json.getJSONArray("streams")
            if (rows.length() > PAGE_SIZE) throw invalidIndex()
            val documents = (0 until rows.length()).mapNotNull { index ->
                val row = rows.getJSONObject(index)
                val metadata = row.optJSONObject("metadata")
                val document = metadata?.optString("source") == PC_IMPORT_SOURCE || metadata?.optJSONObject("document") != null
                if (document && matchesVehicle(vehicle, row.getString("vehicle_id"), RemoteVehicleDocument.readVin(row)))
                    RemoteVehicleDocument.fromServer(row) else null
            }
            val next = if (json.isNull("next_cursor")) null else json.exactLong("next_cursor").takeIf { it > after } ?: throw invalidIndex()
            VehicleArchivePage(documents, next)
        } catch (_: JSONException) {
            throw invalidIndex()
        }

        private fun readIndex(input: InputStream, checkActive: () -> Unit): JSONObject {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (out.size() + count > MAX_INDEX_BYTES) throw invalidIndex()
                out.write(buffer, 0, count)
            }
            return try { JSONObject(out.toString(Charsets.UTF_8.name())) } catch (_: JSONException) { throw invalidIndex() }
        }
    }
}

private val STREAM_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private const val PC_IMPORT_SOURCE = "expediente_pc_aportado_por_victor"
private fun JSONObject.exactLong(key: String): Long = when (val value = get(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> throw invalidIndex()
}

private fun matchesVehicle(vehicle: Vehicle, remoteId: String, remoteVin: String?): Boolean {
    val vin = vehicle.vin?.let(VinIdentity::normalize)
    if (vin != null && remoteVin != null && vin != remoteVin) return false
    return vehicle.id == remoteId || (remoteVin != null && vin == remoteVin)
}

private fun invalidIndex(): IOException = CloudArchiveFailure("El servidor devolvió una lista de archivos no válida.")
private fun changedConfiguration(): Nothing = throw CloudArchiveFailure("Ha cambiado la configuración del archivo privado. Consulta el servidor de nuevo.")
