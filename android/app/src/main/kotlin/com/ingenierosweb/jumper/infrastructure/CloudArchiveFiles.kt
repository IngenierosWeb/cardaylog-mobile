package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import com.ingenierosweb.jumper.application.CloudArchivePolicy
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

data class CloudArchiveSource(val vehicleId: String, val path: String, val file: File, val metadata: JSONObject)

/** Reads registry namespaces without rewriting the registry while another screen is editing it. */
class CloudArchiveScanner(private val context: Context, private val checkActive: () -> Unit = {}) {
    fun scanCurrent(): List<CloudArchiveSource> = scan(currentOnly = true)

    fun scan(currentOnly: Boolean = false): List<CloudArchiveSource> {
        checkActive()
        val registryFile = File(context.filesDir, "vehicles.json")
        val registry = if (!hasSymlinkAncestor(registryFile) && (registryFile.exists() || File(registryFile.path + ".bak").exists())) cloudReadCommitted(registryFile) else JSONObject()
        val legacy = registry.optString("legacy_id").takeIf { it.matches(Regex("[A-Za-z0-9-]+")) && it !in setOf("device", "unassigned") && !it.startsWith("discovery-") } ?: "legacy"
        val roots = linkedMapOf(legacy to (File(context.filesDir, "diagnostics") to JSONObject()))
        val activeVehicle = registry.optString("active_id").ifBlank { legacy }
        val rows = registry.optJSONArray("vehicles")
        if (rows != null) for (index in 0 until rows.length()) {
            checkActive()
            val vehicle = rows.optJSONObject(index) ?: continue
            val id = vehicle.optString("id")
            if (!id.matches(Regex("[A-Za-z0-9-]+")) || id.startsWith("discovery-") || id in setOf("device", "unassigned")) continue
            roots[id] = (if (id == legacy) File(context.filesDir, "diagnostics") else File(context.filesDir, "vehicles/$id/diagnostics")) to vehicle
        }
        val vehicleDirectory = File(context.filesDir, "vehicles")
        if (!currentOnly && !hasSymlinkAncestor(vehicleDirectory)) vehicleDirectory.listFiles().orEmpty().forEach { directory ->
            val id = directory.name
            if (directory.isDirectory && id.matches(Regex("[A-Za-z0-9-]+")) && (id == "unassigned" || id.startsWith("discovery-")))
                roots[id] = File(directory, "diagnostics") to JSONObject()
        }
        roots["device"] = File(context.filesDir, "app-diagnostics") to JSONObject()
        val sources = roots.flatMap { (id, entry) ->
            val (root, vehicle) = entry
            if (currentOnly && id != activeVehicle && id != "device" || !root.isDirectory || hasSymlinkAncestor(root)) emptyList() else {
                val canonical = root.canonicalFile
                val running = File(root, "running.json")
                val activeSession = if (!hasSymlinkAncestor(running)) runCatching {
                    cloudReadCommitted(running).optString("id")
                }.getOrNull() else null
                root.walkTopDown().onEnter { directory ->
                    checkActive()
                    val relative = directory.relativeTo(root).invariantSeparatorsPath
                    val currentDirectory = !currentOnly || relative.isBlank() || relative == "latest" || relative == "victron" ||
                        activeSession != null && (relative == "sessions" || relative == "sessions/$activeSession" || relative.startsWith("sessions/$activeSession/"))
                    !Files.isSymbolicLink(directory.toPath()) && directory.canonicalFile.toPath().startsWith(canonical.toPath()) &&
                        directory.name != "discovery" && !directory.name.startsWith("discovery-") && currentDirectory && !isDemo(directory)
                }.filter { file ->
                    checkActive()
                    file.isFile && !Files.isSymbolicLink(file.toPath()) && !file.name.endsWith(".bak") && !file.name.endsWith(".new") &&
                        file.canonicalFile.toPath().startsWith(canonical.toPath())
                }.mapNotNull { file ->
                    val path = file.relativeTo(root).invariantSeparatorsPath
                    if (currentOnly && !(activeSession != null && path.startsWith("sessions/$activeSession/")) &&
                        CloudArchiveBatch.priority(path) != 0) return@mapNotNull null
                    if (VehicleDocumentStore.isManifest(path)) return@mapNotNull null
                    val pending = id == "unassigned" || id.startsWith("discovery-")
                    val metadata = JSONObject().put("identity_pending", pending)
                    metadata.put("current_namespace", id == "device" || id == registry.optString("active_id"))
                    if (!pending && id != "device") metadata.put("vehicle", DiagnosticRedaction.json(vehicle))
                    else metadata.put("namespace", if (id == "device") "device" else "pending-identification")
                    metadata.put("recent", System.currentTimeMillis() - file.lastModified() in 0..300_000L)
                    metadata.put("active_session", activeSession != null && path.startsWith("sessions/$activeSession/"))
                    VehicleDocumentStore.archiveMetadata(root, path)?.let { metadata.put("document", it) }
                    CloudArchiveSource(id, path, file, metadata)
                }.toList()
            }
        }.toMutableList()
        if (registryFile.isFile && !hasSymlinkAncestor(registryFile)) sources += CloudArchiveSource(
            "device", "vehicle-registry.json", registryFile, JSONObject().put("namespace", "device")
                .put("current_namespace", true)
                .put("recent", System.currentTimeMillis() - registryFile.lastModified() in 0..300_000L))
        return sources.sortedWith(compareBy({ CloudArchiveBatch.priority(it.path) }, { it.vehicleId }, { it.path }))
    }

    private fun isDemo(directory: File): Boolean {
        val meta = File(directory, "session.json")
        if (!meta.exists() && !File(meta.path + ".bak").exists()) return false
        if (Files.isSymbolicLink(meta.toPath())) return true
        return runCatching { cloudReadCommitted(meta).optBoolean("demo") }.getOrDefault(true)
    }

    private fun hasSymlinkAncestor(file: File): Boolean {
        var current: File? = file
        while (current != null) {
            if (Files.isSymbolicLink(current.toPath())) return true
            if (current == context.filesDir) return false
            current = current.parentFile
        }
        return true
    }
}

/** A single durable pending block survives process death and is retried byte for byte before newer data. */
class CloudArchiveEngine(
    private val directory: File,
    private val producerId: String,
    private val checkActive: () -> Unit = {},
    private val onProgress: (Long) -> Unit = {},
    private val upload: (JSONObject) -> Long,
) {
    init { directory.mkdirs() }
    private val pending = File(directory, "pending.json")
    // One serial batch owns these cursors. Every send still validates the current source stat/prefix.
    private val cursors = object : LinkedHashMap<String, JSONObject>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JSONObject>?): Boolean = size > 8192
    }
    var confirmedChunks: Long = 0
        private set

    fun flushPending() {
        if (!pending.exists() && !File(pending.path + ".bak").exists()) return
        checkActive()
        val saved = cloudRead(pending)
        val request = saved.getJSONObject("request")
        val size = Base64.decode(request.getString("data_base64"), Base64.DEFAULT).size
        val next = upload(request)
        if (!CloudArchivePolicy.acceptsAck(request.getLong("offset"), size, next)) throw IOException("ACK inválido")
        writeCursor(File(directory, saved.getString("cursor_key") + ".json"), saved.getJSONObject("next_cursor"))
        AtomicFile(pending).delete()
        confirmedChunks++
        onProgress(size.toLong())
    }

    /** Returns false at a chunk budget or a concurrent rewrite; the next call resumes durable ACKs. */
    fun send(source: CloudArchiveSource, maxChunks: Int = Int.MAX_VALUE): Boolean {
        require(maxChunks > 0)
        flushPending()
        checkActive()
        if (Files.isSymbolicLink(source.file.toPath())) return true
        val key = cloudHash((source.vehicleId + "\u0000" + source.path).toByteArray())
        val cursorFile = File(directory, "$key.json")
        val cursor = readCursor(cursorFile)
        val attributes = android.system.Os.lstat(source.file.path)
        val identity = "${attributes.st_dev}:${attributes.st_ino}"
        val sourceStat = statFingerprint(attributes)
        val length = attributes.st_size
        if (cursor.optLong("offset", -1) == length && cursor.optString("source_stat") == sourceStat) return true
        val mode = if (source.file.extension in setOf("jsonl", "csv")) "append" else "snapshot"
        java.io.RandomAccessFile(source.file, "r").use { input ->
            val opened = android.system.Os.fstat(input.fd)
            if (opened.st_dev != attributes.st_dev || opened.st_ino != attributes.st_ino) return false
            val contentGeneration = if (mode == "snapshot") {
                if (cursor.optString("mode") == mode && cursor.optString("source_stat") == sourceStat && cursor.optString("generation").isNotBlank()) {
                    cursor.getString("generation")
                } else {
                    val hash = digestPrefix(input, length).digest().hex()
                    if (statFingerprint(android.system.Os.fstat(input.fd)) != sourceStat) return false
                    hash
                }
            } else ""
            var offset = cursor.optLong("offset", 0)
            var generation = cursor.optString("generation")
            var prefixDigest = if (offset in 0..length) digestPrefix(input, offset) else MessageDigest.getInstance("SHA-256")
            val prefixFingerprint = digestValue(prefixDigest)
            val continues = generation.isNotBlank() && cursor.optString("mode") == mode && cursor.optString("file_identity") == identity &&
                offset in 0..length && cursor.optString("fingerprint") == prefixFingerprint &&
                (mode != "snapshot" || generation == contentGeneration)
            if (!continues) {
                offset = 0
                generation = if (mode == "snapshot") contentGeneration else UUID.randomUUID().toString()
                prefixDigest = MessageDigest.getInstance("SHA-256")
                input.seek(0)
            }
            if (offset == length && (length > 0 || continues || mode == "append")) {
                if (continues && runCatching { statFingerprint(source.file) }.getOrNull() == sourceStat) {
                    cursor.put("source_stat", sourceStat)
                    writeCursor(cursorFile, cursor)
                }
                return true
            }
            var validatedStat = sourceStat
            var confirmedFingerprint = if (continues) cursor.getString("fingerprint") else cloudHash(byteArrayOf())
            var chunks = 0
            do {
                checkActive()
                val before = android.system.Os.fstat(input.fd)
                if (before.st_size < length) return false
                if (mode == "snapshot" && statFingerprint(before) != sourceStat) return false
                if (statFingerprint(before) != validatedStat) {
                    prefixDigest = digestPrefix(input, offset)
                    if (digestValue(prefixDigest) != confirmedFingerprint) return false
                }
                input.seek(offset)
                val count = minOf(CloudArchivePolicy.MAX_CHUNK.toLong(), length - offset).toInt()
                val bytes = ByteArray(count)
                input.readFully(bytes)
                prefixDigest.update(bytes)
                val fingerprint = digestValue(prefixDigest)
                val after = android.system.Os.fstat(input.fd)
                if (mode == "snapshot" && statFingerprint(after) != sourceStat) return false
                if (mode == "append" && statFingerprint(after) != statFingerprint(before)) {
                    // A growing source is allowed only after its captured prefix is verified again.
                    if (digestPrefix(input, offset + count).digest().hex() != fingerprint) return false
                }
                validatedStat = statFingerprint(android.system.Os.fstat(input.fd))
                val metadata = JSONObject(source.metadata.toString()).put("source_length", length).put("captured_ms", System.currentTimeMillis())
                require(metadata.toString().toByteArray().size <= 8192) { "Metadatos demasiado grandes" }
                val request = JSONObject().put("schema_version", 1).put("producer_id", producerId).put("vehicle_id", source.vehicleId)
                    .put("path", source.path).put("generation", generation).put("mode", mode).put("offset", offset)
                    .put("data_base64", Base64.encodeToString(bytes, Base64.NO_WRAP)).put("sha256", cloudHash(bytes)).put("metadata", metadata)
                val nextCursor = JSONObject().put("mode", mode).put("generation", generation).put("offset", offset + count)
                    .put("fingerprint", fingerprint).put("file_identity", identity)
                if (runCatching { statFingerprint(source.file) }.getOrNull() == sourceStat) nextCursor.put("source_stat", sourceStat)
                cloudWrite(pending, JSONObject().put("request", request).put("cursor_key", key).put("next_cursor", nextCursor))
                flushPending()
                offset += count
                confirmedFingerprint = fingerprint
                chunks++
            } while (offset < length && chunks < maxChunks)
            return offset == length
        }
    }

    /** Only a valid ACK creates this cursor; file changes invalidate the displayed confirmation. */
    fun confirmedBytes(source: CloudArchiveSource): Long? = runCatching {
        if (Files.isSymbolicLink(source.file.toPath())) return@runCatching null
        val key = cloudHash((source.vehicleId + "\u0000" + source.path).toByteArray())
        val cursorFile = File(directory, "$key.json")
        if (!cursorFile.exists() && !File(cursorFile.path + ".bak").exists()) return@runCatching null
        val cursor = readCursor(cursorFile)
        val stat = android.system.Os.lstat(source.file.path)
        if (cursor.optString("source_stat") != statFingerprint(stat)) return@runCatching null
        cursor.optLong("offset", -1).takeIf { it in 0..stat.st_size }
    }.getOrNull()

    private fun readCursor(file: File): JSONObject = cursors.getOrPut(file.name) {
        if (file.exists() || File(file.path + ".bak").exists()) cloudReadCommitted(file) else JSONObject()
    }

    private fun writeCursor(file: File, value: JSONObject) {
        cloudWrite(file, value)
        cursors[file.name] = JSONObject(value.toString())
    }

    private fun digestPrefix(input: RandomAccessFile, length: Long): MessageDigest {
        val digest = MessageDigest.getInstance("SHA-256")
        input.seek(0)
        var left = length
        val buffer = ByteArray(64 * 1024)
        while (left > 0) {
            checkActive()
            val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (count < 0) throw IOException("El archivo ha cambiado")
            digest.update(buffer, 0, count)
            left -= count
        }
        return digest
    }

    private fun digestValue(digest: MessageDigest): String =
        runCatching { (digest.clone() as MessageDigest).digest().hex() }
            .getOrElse { throw IOException("No se pudo conservar la huella del prefijo", it) }

    private fun statFingerprint(file: File): String = statFingerprint(android.system.Os.lstat(file.path))
    private fun statFingerprint(stat: android.system.StructStat): String = stat.let {
        "${it.st_dev}:${it.st_ino}:${it.st_size}:${it.st_mtim.tv_sec}:${it.st_mtim.tv_nsec}:${it.st_ctim.tv_sec}:${it.st_ctim.tv_nsec}"
    }
}

internal fun cloudRead(file: File): JSONObject = AtomicFile(file).openRead().bufferedReader().use { JSONObject(it.readText()) }
// AtomicFile.openRead can remove a writer's staging file. Independent readers only observe committed bytes.
internal fun cloudReadCommitted(file: File): JSONObject = (File(file.path + ".bak").takeIf { it.exists() } ?: file)
    .bufferedReader().use { JSONObject(it.readText()) }
internal fun cloudWrite(file: File, json: JSONObject) {
    file.parentFile?.mkdirs()
    val atomic = AtomicFile(file)
    val stream = atomic.startWrite()
    try { stream.write(json.toString().toByteArray()); atomic.finishWrite(stream) }
    catch (error: Throwable) { atomic.failWrite(stream); throw error }
}
internal fun cloudHash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
