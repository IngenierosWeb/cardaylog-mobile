package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.util.AtomicFile
import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.domain.VictronDevice
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Immutable blocks live inside diagnostics, so existing ZIP and cloud queues see every commit. */
class VictronBluetoothHistoryStore(
    context: Context,
    private val vehicleId: String,
    private val device: VictronDevice,
    private val onBlockPersisted: () -> Unit = {},
    private val onPersisted: () -> Unit = {},
) : VictronHistoryDownloadSink {
    private val address = normalizeBluetoothAddress(device.address)
    private val root: File
    private var identity: JSONObject? = null
    private var coverage: MutableMap<Triple<Int, Int, Int>, MutableSet<Long>>? = null
    private var inventoryLoaded = false
    private val sampleKeys = mutableSetOf<String>()
    private var storedBlocks = 0
    private var oldestEpochMs: Long? = null
    private var newestEpochMs: Long? = null
    private var historyContext: JSONObject? = null

    init {
        require(vehicleId.matches(Regex("[A-Za-z0-9-]+")))
        require(address.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")))
        root = File(context.filesDir, "diagnostics/victron/bluetooth/${address.replace(":", "")}")
    }

    override suspend fun bind(identity: VictronHistoryDeviceIdentity) = synchronized(COMMIT_LOCK) {
        val file = File(root, "identity.json")
        val previous = if (exists(file)) read(file) else null
        val previousSerial = previous?.optString("serial")?.takeIf { it.isNotBlank() && it != "null" }
        require(previous == null || previous.getInt("product_id") == identity.productId) { "El producto de esta dirección Bluetooth ha cambiado" }
        require(previousSerial == null || identity.serial == null || previousSerial == identity.serial) { "El número de serie no coincide con el equipo guardado" }
        val history = historyContext()
        val previousFirmware = history.optString("firmware_hex").takeIf { it.isNotBlank() && it != "null" }
        if (previousFirmware != null && identity.firmwareHex != null && previousFirmware != identity.firmwareHex) {
            rotateHistory(history)
        }
        if (identity.firmwareHex != null) history.put("firmware_hex", identity.firmwareHex)
        write(File(root, "history-context.json"), history)
        val json = JSONObject().put("schema_version", 1).put("source", "victron_connected_bluetooth")
            .put("vehicle_id", vehicleId).put("address", address).put("kind", device.kind.name).put("name", device.name)
            .put("instance", identity.instance).put("product_id", identity.productId)
            .put("serial", identity.serial ?: previousSerial ?: JSONObject.NULL)
            .put("serial_read_in_current_connection", identity.serial != null)
            .put("model", identity.model ?: JSONObject.NULL).put("firmware_hex", identity.firmwareHex ?: JSONObject.NULL)
            .put("hardware_hex", identity.hardwareHex ?: JSONObject.NULL)
            .put("identity_quality", if (identity.serial != null) "product_and_serial" else "product_and_configured_address")
        write(file, json)
        this.identity = json
        runCatching(onPersisted)
        Unit
    }

    override suspend fun persist(record: VictronHistoryDownloadRecord): Boolean = synchronized(COMMIT_LOCK) {
        val bound = requireNotNull(identity) { "Primero identifica el equipo" }
        updateHistoryContext(record)
        val stable = encode(record)
        val hash = hash(stable.toString().toByteArray(Charsets.UTF_8))
        val file = File(root, "blocks/$hash.json")
        if (exists(file)) {
            verifiedBlock(file)
            return@synchronized false
        }
        val encoded = stable.put("content_sha256", hash).put("captured_epoch_ms", record.capturedEpochMs)
            .put("identity", JSONObject(bound.toString()))
        write(file, encoded)
        // Cache changes only after the atomic publication has succeeded.
        coverage?.let { addCoverage(encoded, it) }
        if (inventoryLoaded) addInventory(encoded)
        // Only a newly verified, atomically committed block counts as real reception.
        runCatching(onBlockPersisted)
        runCatching(onPersisted)
        true
    }

    override suspend fun covers(trendIndex: Int, resolution: Int, reference: Long, count: Int, interval: Int): Boolean = synchronized(COMMIT_LOCK) {
        if (count <= 0 || interval <= 0 || reference < (count - 1L) * interval) return@synchronized false
        if (coverage == null) {
            historyContext()
            val loaded = mutableMapOf<Triple<Int, Int, Int>, MutableSet<Long>>()
            val directory = File(root, "blocks")
            directory.listFiles()?.filter { it.isFile && it.extension == "json" }?.forEach { file ->
                addCoverage(verifiedBlock(file), loaded)
            }
            coverage = loaded
        }
        val references = coverage!![Triple(trendIndex, resolution, interval)] ?: return@synchronized false
        (0 until count).all { reference - it.toLong() * interval in references }
    }

    override suspend fun state(progress: VictronHistoryDownloadProgress) = synchronized(COMMIT_LOCK) {
        val file = File(root, "status.json")
        val previous = if (exists(file)) read(file) else JSONObject()
        val lastCompleted = if (progress.phase == "complete") progress.completedEpochMs
            else if (previous.isNull("last_completed_epoch_ms")) null else previous.optLong("last_completed_epoch_ms")
        val knownSamples = progress.samples.takeIf { it > 0 } ?: previous.optLong("samples")
        val knownBlocks = progress.blocks.takeIf { it > 0 } ?: previous.optInt("blocks")
        loadInventory()
        val rangeRows = JSONArray(progress.ranges.map { range -> JSONObject()
            .put("channel", range.channel).put("resolution", range.resolution).put("interval_seconds", range.intervalSeconds)
            .put("expected_samples", range.expectedSamples).put("saved_samples", range.savedSamples).put("phase", range.phase) })
        val json = JSONObject().put("schema_version", 2).put("source", "victron_connected_bluetooth")
            .put("stored_samples", sampleKeys.size.toLong()).put("stored_blocks", storedBlocks)
            .put("oldest_epoch_ms", oldestEpochMs ?: JSONObject.NULL).put("newest_epoch_ms", newestEpochMs ?: JSONObject.NULL)
            .put("channel_number", progress.channelNumber).put("channel_count", progress.channelCount).put("ranges", rangeRows)
            .put("vehicle_id", vehicleId).put("address", address).put("name", device.name).put("kind", device.kind.name)
            .put("phase", progress.phase).put("detail", progress.detail).put("blocks", knownBlocks)
            .put("samples", knownSamples).put("session_blocks", progress.blocks).put("session_samples", progress.samples)
            .put("counts_basis", if (progress.samples > 0) "current_session_received" else "previous_session_received")
            .put("completed_epoch_ms", progress.completedEpochMs ?: JSONObject.NULL)
            .put("last_completed_epoch_ms", lastCompleted ?: JSONObject.NULL)
            .put("updated_epoch_ms", System.currentTimeMillis()).put("coverage", if (progress.phase == "complete") "available_device_history" else "partial")
        write(file, json)
        runCatching(onPersisted)
        Unit
    }

    fun summary(): VictronHistoryDownloadProgress? = synchronized(COMMIT_LOCK) {
        val file = File(root, "status.json")
        if (!exists(file)) return@synchronized null
        runCatching {
            val json = read(file)
            VictronHistoryDownloadProgress(json.getString("phase"), json.getString("detail"), json.getInt("blocks"),
                json.getLong("samples"), when {
                    !json.isNull("completed_epoch_ms") -> json.getLong("completed_epoch_ms")
                    !json.isNull("last_completed_epoch_ms") -> json.getLong("last_completed_epoch_ms")
                    else -> null
                }, channelNumber = json.optInt("channel_number"), channelCount = json.optInt("channel_count"),
                ranges = json.optJSONArray("ranges")?.let { rows -> (0 until rows.length()).map { i ->
                    val r = rows.getJSONObject(i)
                    VictronHistoryRangeProgress(r.getInt("channel"), r.getInt("resolution"), r.getInt("interval_seconds"),
                        r.getInt("expected_samples"), r.getInt("saved_samples"), r.getString("phase"))
                } } ?: emptyList(), storedSamples = json.optLong("stored_samples"), storedBlocks = json.optInt("stored_blocks"),
                oldestEpochMs = if (json.isNull("oldest_epoch_ms")) null else json.getLong("oldest_epoch_ms"),
                newestEpochMs = if (json.isNull("newest_epoch_ms")) null else json.getLong("newest_epoch_ms"),
                updatedEpochMs = json.optLong("updated_epoch_ms"))
        }.getOrElse { VictronHistoryDownloadProgress("error", "No se puede leer el estado guardado del histórico") }
    }

    /** Recounts committed blocks off the UI thread, including a crash before the last status write. */
    fun refreshInventorySummary(): VictronHistoryDownloadProgress? = synchronized(COMMIT_LOCK) {
        val file = File(root, "status.json")
        if (!exists(file)) return@synchronized null
        val json = read(file)
        loadInventory()
        val previousOldest = if (json.isNull("oldest_epoch_ms")) null else json.getLong("oldest_epoch_ms")
        val previousNewest = if (json.isNull("newest_epoch_ms")) null else json.getLong("newest_epoch_ms")
        if (!json.has("stored_samples") || json.optLong("stored_samples") != sampleKeys.size.toLong() ||
            json.optInt("stored_blocks") != storedBlocks || previousOldest != oldestEpochMs || previousNewest != newestEpochMs) {
            json.put("stored_samples", sampleKeys.size.toLong()).put("stored_blocks", storedBlocks)
                .put("oldest_epoch_ms", oldestEpochMs ?: JSONObject.NULL).put("newest_epoch_ms", newestEpochMs ?: JSONObject.NULL)
                .put("updated_epoch_ms", System.currentTimeMillis())
            write(file, json)
        }
        summary()
    }

    private fun loadInventory() {
        if (inventoryLoaded) return
        sampleKeys.clear(); storedBlocks = 0; oldestEpochMs = null; newestEpochMs = null
        File(root, "blocks").listFiles()?.filter { it.isFile && it.extension == "json" }?.forEach { addInventory(verifiedBlock(it)) }
        inventoryLoaded = true
    }

    private fun addInventory(block: JSONObject) {
        storedBlocks++
        if (block.optString("category") != "trend") return
        val prefix = listOf(block.optString("history_generation"), block.optInt("trend_index"),
            block.optInt("resolution"), block.optInt("interval_seconds")).joinToString(":")
        val points = block.optJSONArray("samples") ?: return
        for (i in 0 until points.length()) {
            val point = points.getJSONObject(i)
            sampleKeys += "$prefix:${point.getLong("reference")}"
            if (!point.isNull("epoch_seconds")) {
                val ms = point.getLong("epoch_seconds") * 1000
                oldestEpochMs = minOf(oldestEpochMs ?: ms, ms)
                newestEpochMs = maxOf(newestEpochMs ?: ms, ms)
            }
        }
    }

    private fun encode(record: VictronHistoryDownloadRecord): JSONObject = JSONObject()
        .put("schema_version", 1).put("source", "victron_connected_bluetooth").put("vehicle_id", vehicleId)
        .put("address", address).put("kind", device.kind.name).put("category", record.category).put("register", record.register)
        .put("history_generation", historyContext().getString("generation"))
        .put("raw_hex", record.raw.hex()).put("trend_index", record.trendIndex ?: JSONObject.NULL)
        .put("resolution", record.resolution ?: JSONObject.NULL).put("requested_reference", record.requestedReference ?: JSONObject.NULL)
        .put("requested_count", record.requestedCount ?: JSONObject.NULL).put("interval_seconds", record.intervalSeconds ?: JSONObject.NULL)
        .put("channel_register", record.channelRegister ?: JSONObject.NULL).put("channel_name", record.channelName ?: JSONObject.NULL)
        .put("sample_type", record.sampleType ?: JSONObject.NULL).put("scale", record.scale ?: JSONObject.NULL)
        .put("unit", record.unit ?: JSONObject.NULL).put("detail", record.detail ?: JSONObject.NULL)
        .put("samples", JSONArray(record.samples.map { sample -> JSONObject().put("reference", sample.reference)
            .put("raw", sample.raw ?: JSONObject.NULL).put("value", sample.value ?: JSONObject.NULL)
            .put("epoch_seconds", sample.epochSeconds ?: JSONObject.NULL).put("time_quality", sample.timeQuality) }))

    private fun addCoverage(block: JSONObject, target: MutableMap<Triple<Int, Int, Int>, MutableSet<Long>>) {
        if (block.optString("history_generation") != historyContext().getString("generation")) return
        if (block.optString("category") != "trend" || block.isNull("trend_index") || block.isNull("resolution") || block.isNull("interval_seconds")) return
        val interval = block.getInt("interval_seconds")
        if (interval <= 0) return
        val key = Triple(block.getInt("trend_index"), block.getInt("resolution"), interval)
        val points = block.getJSONArray("samples")
        for (i in 0 until points.length()) target.getOrPut(key) { mutableSetOf() } += points.getJSONObject(i).getLong("reference")
    }

    private fun write(file: File, json: JSONObject) {
        check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try { output.write(json.toString().toByteArray(Charsets.UTF_8)); output.fd.sync(); atomic.finishWrite(output) }
        catch (error: Throwable) { atomic.failWrite(output); throw error }
    }
    private fun exists(file: File) = file.exists() || File(file.path + ".bak").exists()
    private fun read(file: File) = AtomicFile(file).openRead().use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
    private fun verifiedBlock(file: File): JSONObject {
        val json = read(file)
        require(json.getString("content_sha256") == file.nameWithoutExtension) { "Bloque histórico anterior dañado" }
        val content = JSONObject(json.toString())
        content.remove("content_sha256"); content.remove("captured_epoch_ms"); content.remove("identity")
        require(hash(content.toString().toByteArray(Charsets.UTF_8)) == file.nameWithoutExtension) { "El contenido de un bloque histórico no coincide" }
        return json
    }
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun historyContext(): JSONObject {
        historyContext?.let { return it }
        val file = File(root, "history-context.json")
        return (if (exists(file)) read(file) else JSONObject().put("generation", UUID.randomUUID().toString()))
            .also { require(it.getString("generation").isNotBlank()); historyContext = it }
    }

    private fun rotateHistory(history: JSONObject) {
        history.put("generation", UUID.randomUUID().toString())
        history.remove("catalogue_sha256"); history.remove("last_reference")
        coverage = null
    }

    private fun updateHistoryContext(record: VictronHistoryDownloadRecord) {
        if (record.category !in setOf("catalogue", "last_reference")) return
        val history = historyContext()
        if (record.category == "catalogue") {
            val next = hash(record.raw)
            val previous = history.optString("catalogue_sha256").takeIf { it.isNotBlank() }
            if (previous != null && previous != next) rotateHistory(history)
            history.put("catalogue_sha256", next)
        } else {
            require(record.raw.size == 4)
            val next = record.raw.withIndex().fold(0L) { value, (index, byte) -> value or ((byte.toLong() and 255) shl (index * 8)) }
            if (history.has("last_reference") && next < history.getLong("last_reference")) {
                val catalogue = history.optString("catalogue_sha256")
                rotateHistory(history)
                if (catalogue.isNotBlank()) history.put("catalogue_sha256", catalogue)
            }
            history.put("last_reference", next)
        }
        // Commit generation changes before any block can be published or treated as covered.
        write(File(root, "history-context.json"), history)
    }

    companion object { private val COMMIT_LOCK = Any() }
}
