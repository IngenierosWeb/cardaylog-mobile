package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.ArchiveFileProgress
import com.ingenierosweb.jumper.application.ArchiveForegroundPolicy
import org.json.JSONObject
import java.io.File
import java.time.Instant

/** ACKs count only for the source version validated by the engine, not merely an equal byte length. */
internal class CloudArchiveInventoryProgress {
    private data class Item(val total: Long, val confirmed: Long, val complete: Boolean, val operational: Boolean)
    private val items = mutableMapOf<String, Item>()
    private val sources = mutableMapOf<String, CloudArchiveSource>()
    var completeInventory = false
        private set

    fun replace(sources: List<CloudArchiveSource>, completeInventory: Boolean = false, confirmation: (CloudArchiveSource) -> Long?) {
        this.completeInventory = false
        items.clear()
        this.sources.clear()
        sources.forEach { review(it, confirmation(it)) }
        this.completeInventory = completeInventory
    }

    fun review(source: CloudArchiveSource, confirmedBytes: Long?) {
        if (source.vehicleId == "device" && source.path in setOf(STATUS_PATH, "upload-lifecycle-latest.json")) return
        val key = source.vehicleId + "\u0000" + source.path
        if (!source.file.isFile) { items.remove(key); sources.remove(key); return }
        val length = source.file.length()
        val confirmed = confirmedBytes?.takeIf { it in 0..length }
        val emptyAppend = length == 0L && source.file.extension in setOf("csv", "jsonl")
        items[key] = Item(length, confirmed ?: 0, confirmed == length || emptyAppend, ArchiveForegroundPolicy.isOperationalSource(source.path))
        sources[key] = source
    }

    fun snapshot(): ArchiveFileProgress = ArchiveFileProgress(items.size, items.values.count { it.complete },
        items.values.sumOf { it.total }, items.values.sumOf { it.confirmed })
    fun meaningfulPendingBytes(): Long = items.values.filterNot { it.operational }.sumOf { it.total - it.confirmed }
    fun recheck(confirmation: (CloudArchiveSource) -> Long?) {
        sources.values.toList().forEach { review(it, confirmation(it)) }
    }
    fun markPartial() { completeInventory = false }

    fun publish(directory: File, checkedMs: Long): Boolean {
        val state = snapshot()
        val file = File(directory, STATUS_PATH)
        val previous = runCatching { cloudReadCommitted(file) }.getOrNull()
        if (previous != null && previous.optLong("total_files") == state.totalFiles.toLong() &&
            previous.optLong("confirmed_files") == state.confirmedFiles.toLong() &&
            previous.optLong("known_total_bytes") == state.totalBytes && previous.optLong("confirmed_bytes") == state.confirmedBytes &&
            previous.optBoolean("inventory_scan_complete") == completeInventory) return false
        cloudWrite(file, JSONObject().put("schema_version", 1).put("observed_at", Instant.ofEpochMilli(checkedMs).toString())
            .put("scope", "known_eligible_inventory").put("total_files", state.totalFiles).put("confirmed_files", state.confirmedFiles)
            .put("inventory_scan_complete", completeInventory)
            .put("known_total_bytes", state.totalBytes).put("confirmed_bytes", state.confirmedBytes)
            .put("known_pending_bytes", state.totalBytes - state.confirmedBytes))
        // This diagnostic must not create a self-triggering upload loop or count its own changing bytes.
        return true
    }

    companion object { const val STATUS_PATH = "archive-progress-latest.json" }
}
