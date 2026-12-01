package com.ingenierosweb.jumper.infrastructure

import android.os.SystemClock
import org.json.JSONObject
import java.io.File

/** Short, fair passes keep current snapshots moving while old files resume from durable ACKs. */
class CloudArchiveBatch(
    private val directory: File,
    private val engine: CloudArchiveEngine,
    private val elapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val checkActive: () -> Unit = {},
) {
    fun run(
        sources: List<CloudArchiveSource>,
        maxHistoryChunks: Int = 32,
        refreshCurrent: (() -> List<CloudArchiveSource>)? = null,
        discoverHistory: (() -> List<CloudArchiveSource>)? = null,
        onReviewed: (CloudArchiveSource, Boolean) -> Unit = { _, _ -> },
    ): Boolean {
        require(maxHistoryChunks > 0)
        val known = sources.associateBy(::key).toMutableMap()
        var lastCurrentMs = elapsedMs()
        fun review(source: CloudArchiveSource): Boolean {
            checkActive()
            val complete = engine.send(source, maxChunks = 1)
            onReviewed(source, complete)
            return complete
        }
        fun group(level: Int) = known.values.filter { priority(it) == level }
            .sortedWith(compareBy({ it.vehicleId }, { it.path }))
        fun drain(items: List<CloudArchiveSource>, level: Int, budget: Int, beforeReview: () -> Unit = {}) {
            if (items.isEmpty()) return
            val positionFile = File(directory, if (level == 2) "history-position.json" else "current-position-$level.json")
            val previous = if (positionFile.exists()) cloudRead(positionFile).optString("after") else ""
            var lastKey = previous
            val first = (items.indexOfFirst { key(it) == previous } + 1) % items.size
            val remaining = ArrayDeque<CloudArchiveSource>(items.size).apply {
                repeat(items.size) { addLast(items[(first + it) % items.size]) }
            }
            var chunks = 0L
            var stalled = 0
            val turnStartedMs = elapsedMs()
            try {
                do {
                    checkActive()
                    beforeReview()
                    val source = remaining.removeFirst()
                    val before = engine.confirmedChunks
                    val complete = review(source)
                    val confirmed = engine.confirmedChunks - before
                    chunks += confirmed
                    lastKey = key(source)
                    if (!complete) remaining.addLast(source)
                    // Confirmed files are discarded for this turn; only stalled pending work counts here.
                    stalled = if (!complete && confirmed == 0L) stalled + 1 else 0
                } while (remaining.isNotEmpty() && chunks < budget && stalled < 64 && elapsedMs() - turnStartedMs < 5000)
            } finally {
                if (lastKey != previous) cloudWrite(positionFile, JSONObject().put("after", lastKey))
            }
        }
        fun reviewCurrent() {
            refreshCurrent?.invoke()?.forEach { known[key(it)] = it }
            drain(group(-1), -1, 8)
            // Live raw data must not rotate behind thousands of recent debug files.
            drain(group(-2), -2, 8)
            drain(group(0), 0, 8)
            drain(group(1), 1, 16)
            lastCurrentMs = elapsedMs()
        }
        reviewCurrent()
        // A growing historical tree must never delay the first live raw-data block.
        discoverHistory?.invoke()?.forEach { known[key(it)] = it }
        // Reserve a historical turn after discovery before refreshing the live lane again.
        if (discoverHistory != null) lastCurrentMs = elapsedMs()
        drain(group(2), 2, maxHistoryChunks) {
            if (elapsedMs() - lastCurrentMs >= 5000) reviewCurrent()
        }
        // Discovery adds debug/current files which were absent from the initial fast scan.
        // They need a turn even when history completes before the five-second refresh.
        if (discoverHistory != null) {
            drain(group(0), 0, 8)
            drain(group(1), 1, 16)
        }
        if (elapsedMs() - lastCurrentMs >= 5000) reviewCurrent()
        return known.values.all { source ->
            val length = source.file.length()
            engine.confirmedBytes(source) == length || length == 0L && source.file.extension in setOf("csv", "jsonl")
        }
    }

    private fun key(source: CloudArchiveSource): String = source.vehicleId + "\u0000" + source.path

    companion object {
        fun priority(source: CloudArchiveSource): Int {
            val base = priority(source.path)
            if (source.metadata.optBoolean("identity_pending") && !source.metadata.optBoolean("current_namespace")) return 2
            val current = source.metadata.optBoolean("current_namespace") || source.metadata.optBoolean("recent")
            if (source.path.startsWith("sessions/") && source.path.substringAfterLast('/') == "session.json" &&
                (source.metadata.optBoolean("active_session") || source.metadata.optBoolean("recent"))) return -1
            // Old discovery events must not share the bounded turn for the current device context.
            if (base == 0 && current && source.path != "app-events.jsonl") return -1
            if (source.metadata.optBoolean("active_session")) return -2
            if (!current && (source.metadata.optBoolean("identity_pending") || base == 1 || source.path == "app-events.jsonl")) return 2
            return if (source.metadata.optBoolean("recent") && base == 2) 1 else base
        }
        fun priority(path: String): Int = when {
            path in setOf("app-events.jsonl", "last-crash.txt", "refuels.json", "heater-log.json", "fuel-configuration-latest.json", "vehicle-registry.json", "debug-collector-status-latest.json") -> 0
            path.startsWith("crashes/") -> 0
            path.startsWith("journal/") || path.startsWith("debug-") || path.startsWith("exits/") ||
                path.startsWith("connection-trace") || path.startsWith("app-events-") -> 1
            path.startsWith("victron/imports/") -> 2
            path.startsWith("victron/bluetooth/") -> if (path.substringAfterLast('/') in
                setOf("status.json", "identity.json", "history-context.json")) 0 else if (path.contains("/transport/")) 1 else 2
            path.startsWith("latest/") || path.substringAfterLast('/').contains("latest") || path.substringAfterLast('/').contains("metadata") -> 0
            path.startsWith("live/") || path.startsWith("victron/") -> 1
            else -> 2
        }
    }
}
