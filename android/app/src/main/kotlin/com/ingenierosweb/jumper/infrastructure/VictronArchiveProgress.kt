package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.ArchiveFileProgress
import com.ingenierosweb.jumper.application.VictronArchiveDeviceProgress

/** Device namespaces remain separate; the continuous readings file is explicitly shared. */
internal object VictronArchiveProgress {
    private val history = Regex("victron/bluetooth/([0-9A-F]{12})/.+")
    private val live = Regex("victron/latest-([0-9A-F]{12})\\.json")

    fun summarize(sources: List<CloudArchiveSource>, engine: CloudArchiveEngine, checkedEpochMs: Long): List<VictronArchiveDeviceProgress> {
        val relevant = sources.filter { it.path.startsWith("victron/") }
        val groups = relevant.mapNotNull { source ->
            (history.matchEntire(source.path) ?: live.matchEntire(source.path))?.groupValues?.get(1)?.let { source.vehicleId to it }
        }.distinct()
        val confirmations = relevant.associateWith { engine.confirmedBytes(it) }
        fun counts(files: List<CloudArchiveSource>): ArchiveFileProgress {
            var total = 0L; var confirmed = 0L; var complete = 0
            for (source in files) {
                val size = source.file.length()
                val bytes = confirmations[source]?.coerceIn(0, size) ?: 0
                total += size; confirmed += bytes
                if (confirmations[source] != null && confirmations[source] == size) complete++
            }
            return ArchiveFileProgress(files.size, complete, total, confirmed)
        }
        return groups.map { (vehicle, address) ->
            val own = relevant.filter { it.vehicleId == vehicle }
            VictronArchiveDeviceProgress(vehicle, address.chunked(2).joinToString(":"),
                counts(own.filter { it.path.startsWith("victron/bluetooth/$address/") }),
                counts(own.filter { it.path == "victron/latest-$address.json" }),
                counts(own.filter { it.path == "victron/readings.jsonl" }), checkedEpochMs)
        }
    }
}
