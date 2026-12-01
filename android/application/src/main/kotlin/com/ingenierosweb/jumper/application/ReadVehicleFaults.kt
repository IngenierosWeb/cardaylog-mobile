package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class VehicleFaultReadResult(val report: FaultReport, val communicationFailure: Exception? = null)

/** Combines compatible readers without waiting for a parked engine to start. */
class ReadVehicleFaults {
    suspend fun execute(
        utc: String,
        onProgress: (FaultScanProgress) -> Unit = {},
        dialect: ObdDialect = ObdDialect.CLASSIC,
        expectedEcu: String? = null,
        exchange: suspend (String) -> String,
    ): VehicleFaultReadResult {
        val total = 4
        var failure: Exception? = null
        suspend fun query(command: String): String {
            currentCoroutineContext().ensureActive()
            failure?.let { throw it }
            return try { exchange(command) } catch (error: Exception) {
                if (error is CancellationException) throw error
                failure = error
                throw error
            }
        }
        if (dialect == ObdDialect.UDS) {
            onProgress(FaultScanProgress(0, 2, "Estado de la ECU (22F401)"))
            val monitor = try {
                StandardObdProtocol.monitor(ObdDataProtocol.standardResponse("0101", query("22F401"), dialect))
            } catch (error: Exception) { if (error is CancellationException) throw error; null }
            onProgress(FaultScanProgress(1, 2, "Averías UDS (${UdsFaultProtocol.command})"))
            val categories = try { UdsFaultProtocol.categories(query(UdsFaultProtocol.command), expectedEcu) }
            catch (error: Exception) {
                if (error is CancellationException) throw error
                listOf(FaultCategory(FaultKind.UDS, FaultStatus.ERROR, emptyList(), "Lectura UDS incompleta: ${error.message.orEmpty().take(120)}", ecu = expectedEcu, sourceCommand = UdsFaultProtocol.command))
            }
            onProgress(FaultScanProgress(2, 2, "Consulta UDS terminada; revisa las ECU disponibles"))
            return VehicleFaultReadResult(FaultReport(utc, monitor?.first, monitor?.second, categories), failure)
        }
        val report = ReadObdFaults().execute(utc, onProgress = { completed, _, current ->
            onProgress(FaultScanProgress(completed, total, current))
        }, exchange = ::query)
        return VehicleFaultReadResult(report, failure)
    }
}
