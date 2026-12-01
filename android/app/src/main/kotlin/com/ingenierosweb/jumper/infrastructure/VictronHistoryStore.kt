package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import com.ingenierosweb.jumper.application.VictronHistoryImportResult
import com.ingenierosweb.jumper.application.VictronHistorySummary
import com.ingenierosweb.jumper.domain.VictronCsv
import com.ingenierosweb.jumper.domain.VictronDeviceKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID

/** Publish one immutable, complete import directory; the cloud scanner never sees staging files. */
class VictronHistoryStore(private val context: Context, private val vehicleId: String) {
    private val root = File(context.filesDir, "diagnostics/victron/imports")
    init { require(vehicleId.matches(Regex("[A-Za-z0-9-]+"))) }

    fun importCsv(bytes: ByteArray, fileName: String, equipmentName: String, kind: VictronDeviceKind,
        checkActive: () -> Unit = {}): VictronHistoryImportResult = synchronized(COMMIT_LOCK) {
        checkActive()
        require(equipmentName.isNotBlank() && equipmentName.length <= 80 && equipmentName.none { it.isISOControl() }) { "Indica un nombre de equipo válido" }
        val safeName = fileName.substringAfterLast('/').substringAfterLast('\\').take(180)
        require(safeName.endsWith(".csv", true) && safeName.none { it.isISOControl() }) { "Selecciona un archivo CSV de medidas" }
        val table = VictronCsv.parse(bytes)
        checkActive()
        val hash = cloudHash(bytes)
        val equipment = cloudHash((kind.name + ":" + equipmentName.trim()).toByteArray()).take(24)
        val destination = File(root, "$equipment/$hash")
        if (destination.exists()) {
            val original = File(destination, "source.csv")
            require(original.isFile && cloudHash(original.readBytes()) == hash && File(destination, "manifest.json").isFile) { "Importación anterior incompleta; conserva el archivo original" }
            return@synchronized VictronHistoryImportResult(hash, true, table.rows.size)
        }
        val stagingRoot = File(context.filesDir, "victron-import-staging").apply { mkdirs() }
        val staging = File(stagingRoot, UUID.randomUUID().toString()).apply { check(mkdir()) }
        try {
            FileOutputStream(File(staging, "source.csv")).use { it.write(bytes); it.fd.sync() }
            checkActive()
            FileOutputStream(File(staging, "rows.jsonl")).use { output ->
                val writer = output.bufferedWriter(Charsets.UTF_8)
                table.rows.forEachIndexed { index, cells ->
                    checkActive()
                    writer.write(JSONObject().put("schema_version", 1).put("row_index", index)
                        .put("cells", JSONArray(cells)).toString())
                    writer.newLine()
                }
                writer.flush(); output.fd.sync()
            }
            val imported = System.currentTimeMillis()
            val manifest = JSONObject().put("schema_version", 1).put("source", "victronconnect_csv_import")
                .put("vehicle_id", vehicleId).put("equipment_name", equipmentName.trim()).put("equipment_id", equipment)
                .put("kind", kind.name).put("original_file_name", safeName).put("source_sha256", hash)
                .put("source_bytes", bytes.size).put("charset", table.charset).put("delimiter", table.delimiter.toString())
                .put("rows", table.rows.size).put("imported_epoch_ms", imported).put("imported_utc", Instant.ofEpochMilli(imported).toString())
                .put("device_association", "declared_by_user").put("measurement_time_interpretation", "not_inferred")
                .put("columns_and_units", "preserved_as_exported").put("historical_coverage", "only_data_in_selected_export")
            FileOutputStream(File(staging, "manifest.json")).use { it.write(manifest.toString().toByteArray()); it.fd.sync() }
            checkActive()
            check(destination.parentFile!!.mkdirs() || destination.parentFile!!.isDirectory)
            Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            VictronHistoryImportResult(hash, false, table.rows.size)
        } finally {
            // Only the private staging directory created by this call can be removed.
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    fun list(): List<VictronHistorySummary> = synchronized(COMMIT_LOCK) {
        if (!root.exists()) return@synchronized emptyList()
        root.walkTopDown().maxDepth(3).filter { it.isFile && it.name == "manifest.json" && !Files.isSymbolicLink(it.toPath()) }
            .mapNotNull { file -> runCatching {
                val json = JSONObject(file.readText())
                require(json.getString("vehicle_id") == vehicleId)
                VictronHistorySummary(json.getString("equipment_id") + ":" + json.getString("source_sha256"),
                    VictronDeviceKind.valueOf(json.getString("kind")), json.getString("equipment_name"),
                    json.getString("original_file_name"), json.getInt("rows"), json.getLong("imported_epoch_ms"), json.getString("source_sha256"))
            }.getOrNull() }.sortedByDescending { it.importedEpochMs }.toList()
    }

    companion object { private val COMMIT_LOCK = Any() }
}
