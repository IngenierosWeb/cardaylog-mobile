package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale

/** Reads only observed diagnostic addresses; transport owns physical header setup and restoration. */
class ReadDetectedEcuFaults {
    suspend fun execute(
        utc: String,
        protocol: ObdProtocol,
        ecus: List<String>,
        onProgress: (FaultScanProgress) -> Unit = {},
        exchange: suspend (targetHeader: String?, command: String) -> String,
    ): VehicleFaultReadResult {
        val detected = ecus.map { it.uppercase(Locale.ROOT) }.distinct().mapNotNull { ecu ->
            UdsFaultProtocol.requestHeader(ecu, protocol)?.let { ecu to it }
        }
        val targets: List<Pair<String?, String?>> = detected.take(32).ifEmpty { listOf(null to null) }
        var total = targets.size * 2 + 1
        var completed = 1
        var failure: Exception? = null
        suspend fun query(header: String?, command: String): String {
            currentCoroutineContext().ensureActive()
            failure?.let { throw it }
            return try { exchange(header, command) } catch (error: Exception) {
                if (error is CancellationException) throw error
                failure = error
                throw error
            }
        }
        onProgress(FaultScanProgress(0, total, "Estado de la ECU (22F401)"))
        val monitor = try {
            StandardObdProtocol.monitor(ObdDataProtocol.standardResponse("0101", query(null, "22F401"), ObdDialect.UDS))
        } catch (error: Exception) { if (error is CancellationException) throw error; null }
        val categories = mutableListOf<FaultCategory>()
        for (target in targets) {
            currentCoroutineContext().ensureActive()
            val (ecu, header) = target
            onProgress(FaultScanProgress(completed, total, "Averías UDS: ${ecu ?: "consulta funcional"} (${UdsFaultProtocol.command})"))
            val previousFailure = failure
            if (previousFailure != null) {
                categories += FaultCategory(FaultKind.UDS, FaultStatus.ERROR, emptyList(),
                    "No se consultó: se perdió la comunicación", ecu = ecu, sourceCommand = UdsFaultProtocol.command)
                completed += 2
                continue
            }
            try {
                onProgress(FaultScanProgress(completed, total, "Formato de averías UDS: ${ecu ?: "consulta funcional"} (${UdsFaultProtocol.formatCommand})"))
                val metadata = UdsFaultProtocol.metadata(query(header, UdsFaultProtocol.formatCommand), ecu)
                completed++
                val primary = UdsFaultProtocol.categories(query(header, UdsFaultProtocol.command), ecu, metadata = metadata)
                categories += primary
                completed++
                if (primary.isNotEmpty() && primary.all { it.status in setOf(FaultStatus.UNSUPPORTED, FaultStatus.NO_DATA) }) {
                    total++
                    onProgress(FaultScanProgress(completed, total, "Averías WWH-OBD: ${ecu ?: "consulta funcional"} (${UdsFaultProtocol.wwhCommand})"))
                    try {
                        categories += UdsFaultProtocol.categories(query(header, UdsFaultProtocol.wwhCommand), ecu, UdsFaultProtocol.wwhCommand)
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        categories += FaultCategory(FaultKind.UDS, FaultStatus.ERROR, emptyList(),
                            "Lectura WWH-OBD incompleta: ${error.message.orEmpty().take(120)}", ecu = ecu, sourceCommand = UdsFaultProtocol.wwhCommand)
                    }
                    completed++
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                categories += FaultCategory(FaultKind.UDS, FaultStatus.ERROR, emptyList(),
                    "Lectura UDS incompleta: ${error.message.orEmpty().take(120)}", ecu = ecu, sourceCommand = UdsFaultProtocol.command)
                completed++
            }
        }
        if (detected.size > 32) {
            categories += FaultCategory(FaultKind.UDS, FaultStatus.ERROR, emptyList(),
                "Quedan ${detected.size - 32} ECU sin consultar: límite de 32 direcciones por lectura", sourceCommand = UdsFaultProtocol.command)
        }
        onProgress(FaultScanProgress(total, total, "Consulta UDS terminada; revisa las ECU disponibles"))
        return VehicleFaultReadResult(FaultReport(utc, monitor?.first, monitor?.second, categories), failure)
    }
}
