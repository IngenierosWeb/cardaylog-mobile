package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.CancellationException

/** A read-only report never represents missing responses as a clean ECU. */
class ReadObdFaults {
    suspend fun execute(
        utc: String,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> },
        exchange: suspend (String) -> String
    ): FaultReport {
        var completed = 0
        suspend fun query(command: String, label: String): String {
            val current = "$label ($command)"
            onProgress(completed, 4, current)
            val response = try {
                exchange(command)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                completed++
                onProgress(completed, 4, current)
                throw error
            }
            completed++
            onProgress(completed, 4, current)
            return response
        }
        val monitor = try { StandardObdProtocol.monitor(query("0101", "Estado de la ECU")) }
            catch (error: Exception) { if (error is CancellationException) throw error; null }
        val categories = listOf(FaultKind.STORED, FaultKind.PENDING, FaultKind.PERMANENT).map { kind ->
            try { StandardObdProtocol.faults(kind, query(kind.command, "Averías: ${kind.label}")) }
            catch (error: Exception) {
                if (error is CancellationException) throw error
                FaultCategory(kind, FaultStatus.ERROR, emptyList(), "La consulta no se completó: ${error.message.orEmpty().take(120)}")
            }
        }
        return FaultReport(utc, monitor?.first, monitor?.second, categories)
    }
}
