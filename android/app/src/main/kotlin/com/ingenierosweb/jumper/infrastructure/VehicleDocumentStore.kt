package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.ingenierosweb.jumper.application.VehicleDocumentCategory
import com.ingenierosweb.jumper.application.VehicleDocumentDetails
import com.ingenierosweb.jumper.application.isVehicleDocumentDate
import com.ingenierosweb.jumper.domain.Vehicle
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Locale

internal data class VehicleDocumentSelection(val uri: Uri, val name: String, val mimeType: String, val size: Long?)

internal data class LocalVehicleDocument(
    val sha256: String,
    val size: Long,
    val originalName: String,
    val mimeType: String,
    val details: VehicleDocumentDetails,
    val importedAt: Long,
    val file: File,
) {
    fun archiveSource(vehicleId: String) = CloudArchiveSource(vehicleId, "documents/$sha256/original.bin", file, JSONObject())
}

internal data class VehicleDocumentImport(val document: LocalVehicleDocument, val duplicate: Boolean)
internal data class DownloadedVehicleDocument(val document: RemoteVehicleDocument, val file: File)

internal class VehicleDocumentStore(private val context: Context) {
    fun selection(uri: Uri): VehicleDocumentSelection {
        if (uri.scheme != "content") throw CloudArchiveFailure("Android no dio acceso a este archivo.")
        val resolver = context.contentResolver
        var name = ""
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = cursor.readColumn(OpenableColumns.DISPLAY_NAME, Cursor::getString).orEmpty()
                size = cursor.readColumn(OpenableColumns.SIZE, Cursor::getLong)?.takeIf { it >= 0 }
            }
        }
        val originalName = documentOriginalName(name)
        return VehicleDocumentSelection(uri, originalName, documentMimeType(resolver.getType(uri), originalName), size)
    }

    fun importSelection(vehicle: Vehicle, selection: VehicleDocumentSelection, details: VehicleDocumentDetails, checkActive: () -> Unit): VehicleDocumentImport {
        if (selection.size != null && selection.size > MAX_VEHICLE_DOCUMENT_BYTES) tooLarge()
        return importDocument(vehicle, selection.name, selection.mimeType, details, checkActive, selection.size) {
            context.contentResolver.openInputStream(selection.uri) ?: throw IOException("Archivo inaccesible")
        }
    }

    fun importDocument(
        vehicle: Vehicle,
        name: String,
        mimeType: String,
        details: VehicleDocumentDetails,
        checkActive: () -> Unit = {},
        expectedSize: Long? = null,
        openSource: () -> InputStream,
    ): VehicleDocumentImport {
        val destination = localRoot(vehicle)
        val originalName = documentOriginalName(name)
        val type = documentMimeType(mimeType, originalName)
        val normalized = details.copy(title = documentText(details.title, 160).ifBlank { originalName })
        if (normalized.date.isNotEmpty() && !isVehicleDocumentDate(normalized.date)) {
            throw CloudArchiveFailure("Escribe una fecha válida con formato AAAA-MM-DD.")
        }
        return stage { temporary ->
            val digest = openSource().use { copyDocument(it, File(temporary, PAYLOAD), expectedSize, checkActive) }
            val folder = File(destination, digest.sha256)
            val manifest = JSONObject().put("sha256", digest.sha256).put("size_bytes", digest.size)
                .put("original_name", originalName).put("mime_type", type).put("imported_ms", System.currentTimeMillis())
                .put("title", normalized.title).put("date", normalized.date).put("category", normalized.category.name)
            cloudWrite(File(temporary, MANIFEST_NAME), manifest)
            synchronized(publishLock) {
                checkActive()
                if (folder.exists()) {
                    val previous = readLocal(folder) ?: throw IOException("Documento existente ilegible")
                    return@synchronized VehicleDocumentImport(previous, duplicate = true)
                }
                publish(temporary, folder)
                VehicleDocumentImport(requireNotNull(readLocal(folder)), duplicate = false)
            }
        }
    }

    fun localDocuments(vehicle: Vehicle): List<LocalVehicleDocument> = packages(localRoot(vehicle))
        .mapNotNull(::readLocal).sortedByDescending { it.importedAt }

    fun saveDownload(
        vehicle: Vehicle,
        scope: String,
        document: RemoteVehicleDocument,
        checkActive: () -> Unit = {},
        openSource: () -> InputStream,
    ): DownloadedVehicleDocument {
        if (!document.matches(vehicle) || !document.downloadable) throw CloudArchiveFailure("El servidor aún no tiene una versión íntegra de este archivo.")
        if (document.size > MAX_VEHICLE_DOCUMENT_BYTES) tooLarge()
        val folder = File(downloadRoot(vehicle, scope), document.key)
        val file = File(folder, PAYLOAD)
        val invalid = File(folder, INVALID)
        val result = DownloadedVehicleDocument(document, file)
        if (file.isFile && file.length() == document.size && file.inputStream().use { hashDocument(it, checkActive) }.sha256 == document.generation) {
            invalid.delete()
            return result
        }
        return stage { temporary ->
            val candidate = File(temporary, PAYLOAD)
            val actual = openSource().use { copyDocument(it, candidate, document.size, checkActive) }
            if (actual.sha256 != document.generation) invalidDownload()
            cloudWrite(File(temporary, MANIFEST_NAME), document.manifest())
            synchronized(publishLock) {
                checkActive()
                if (folder.isDirectory) {
                    // Repair the same version only after the replacement itself has been fully verified.
                    Files.move(candidate.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                    invalid.delete()
                } else publish(temporary, folder)
            }
            result
        }
    }

    fun downloadedDocuments(vehicle: Vehicle, scope: String): List<DownloadedVehicleDocument> = packages(downloadRoot(vehicle, scope))
        .mapNotNull { folder ->
            runCatching {
                val doc = RemoteVehicleDocument.fromServer(readManifest(folder))
                val file = File(folder, PAYLOAD)
                if (!doc.matches(vehicle) || !doc.downloadable || doc.key != folder.name || !file.isFile || file.length() != doc.size || File(folder, INVALID).exists()) null
                else DownloadedVehicleDocument(doc, file)
            }.getOrNull()
        }.sortedByDescending { it.document.updatedAt }

    fun verifyDownload(download: DownloadedVehicleDocument, checkActive: () -> Unit = {}) {
        val expected = download.document
        val actual = download.file.inputStream().use { hashDocument(it, checkActive) }
        if (actual.size != expected.size || actual.sha256 != expected.generation) {
            File(download.file.parentFile, INVALID).createNewFile()
            invalidDownload()
        }
    }

    private fun localRoot(vehicle: Vehicle): File {
        val id = localVehicleId(vehicle)
        val registry = File(context.filesDir, "vehicles.json")
        val legacy = if (registry.exists() || File(registry.path + ".bak").exists()) cloudReadCommitted(registry).optString("legacy_id") else "legacy"
        val diagnostics = if (id == legacy) File(context.filesDir, "diagnostics") else File(context.filesDir, "vehicles/$id/diagnostics")
        return File(diagnostics, "documents")
    }

    private fun downloadRoot(vehicle: Vehicle, scope: String): File {
        require(DOCUMENT_SHA256.matches(scope))
        return File(context.filesDir, "vehicle-document-cache/$scope/${localVehicleId(vehicle)}")
    }

    private fun localVehicleId(vehicle: Vehicle): String = vehicle.id.also {
        require(it.matches(Regex("[A-Za-z0-9-]{1,128}")) && !it.startsWith("discovery-"))
    }

    private fun packages(root: File) = root.listFiles().orEmpty().filter { it.isDirectory && DOCUMENT_SHA256.matches(it.name) }

    private fun readLocal(folder: File): LocalVehicleDocument? = runCatching {
        val json = readManifest(folder)
        val payload = File(folder, PAYLOAD)
        val size = json.getLong("size_bytes")
        if (!payload.isFile || size != payload.length() || json.getString("sha256") != folder.name) return@runCatching null
        LocalVehicleDocument(folder.name, size, json.getString("original_name"), json.getString("mime_type"),
            VehicleDocumentDetails(json.getString("title"), json.getString("date"), VehicleDocumentCategory.valueOf(json.getString("category"))),
            json.getLong("imported_ms"), payload)
    }.getOrNull()

    private fun <T> stage(action: (File) -> T): T {
        // The scanner never sees staged data. Renaming the whole directory commits payload and metadata together.
        val staging = File(context.filesDir, "vehicle-document-staging").apply { mkdirs() }
        val temporary = Files.createTempDirectory(staging.toPath(), "copy-").toFile()
        try { return action(temporary) } finally { temporary.deleteRecursively() }
    }

    private fun publish(temporary: File, folder: File) {
        folder.parentFile?.mkdirs()
        Files.move(temporary.toPath(), folder.toPath(), ATOMIC_MOVE)
    }

    private fun <T> Cursor.readColumn(name: String, read: Cursor.(Int) -> T): T? =
        getColumnIndex(name).takeIf { it >= 0 && !isNull(it) }?.let { read(it) }

    companion object {
        const val MANIFEST_NAME = "vehicle-document.json"
        private const val PAYLOAD = "original.bin"
        private const val INVALID = "invalid"
        private val publishLock = Any()
        private val payloadPattern = Regex("documents/([0-9a-f]{64})/$PAYLOAD")
        private val manifestPattern = Regex("documents/[0-9a-f]{64}/${Regex.escape(MANIFEST_NAME)}")

        fun isManifest(relativePath: String): Boolean = manifestPattern.matches(relativePath)

        fun archiveMetadata(root: File, relativePath: String): JSONObject? {
            val id = payloadPattern.matchEntire(relativePath)?.groupValues?.get(1) ?: return null
            return runCatching { readManifest(File(root, "documents/$id")) }
                .getOrNull()?.takeIf { it.optString("sha256") == id }
        }

        private fun readManifest(folder: File): JSONObject = File(folder, MANIFEST_NAME).let {
            if (it.length() !in 1L..16_384L || Files.isSymbolicLink(it.toPath())) throw IOException("Metadatos ilegibles")
            cloudReadCommitted(it)
        }
    }
}

internal const val MAX_VEHICLE_DOCUMENT_BYTES = 256L * 1024 * 1024
internal val DOCUMENT_SHA256 = Regex("[0-9a-f]{64}")
internal fun documentText(value: String, length: Int): String = value
    .filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }.trim().take(length)

internal fun documentOriginalName(value: String): String = documentText(value.substringAfterLast('/').substringAfterLast('\\'), 160)
    .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "Documento"

internal fun documentMimeType(given: String?, name: String): String {
    val normalized = given.orEmpty().lowercase(Locale.ROOT)
    if (Regex("[a-z0-9][a-z0-9+_.-]{0,63}/[a-z0-9][a-z0-9+_.-]{0,95}").matches(normalized) && normalized != "application/octet-stream") return normalized
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: when (extension) {
        "json" -> "application/json"
        "jsonl", "csv", "md", "log", "hex", "ini", "srec", "txt" -> "text/plain"
        "zip" -> "application/zip"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }
}

private data class DocumentDigest(val size: Long, val sha256: String)

private fun copyDocument(input: InputStream, destination: File, expected: Long?, checkActive: () -> Unit): DocumentDigest =
    destination.outputStream().use { output ->
        hashDocument(input, checkActive) { buffer, count, total ->
            if (expected != null && total > expected) invalidDocumentSize()
            output.write(buffer, 0, count)
        }.also {
            if (expected != null && it.size != expected) invalidDocumentSize()
            output.fd.sync()
        }
    }

private fun hashDocument(input: InputStream, checkActive: () -> Unit, write: (ByteArray, Int, Long) -> Unit = { _, _, _ -> }): DocumentDigest {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        if (total > MAX_VEHICLE_DOCUMENT_BYTES) tooLarge()
        digest.update(buffer, 0, count)
        write(buffer, count, total)
    }
    return DocumentDigest(total, digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
}

private fun tooLarge(): Nothing = throw CloudArchiveFailure("El archivo supera el límite de 256 MiB.")
private fun invalidDocumentSize(): Nothing = throw CloudArchiveFailure("El contenido recibido no coincide con el tamaño declarado del archivo.")
private fun invalidDownload(): Nothing = throw CloudArchiveFailure("La descarga no coincide con el tamaño o la huella del servidor.")
