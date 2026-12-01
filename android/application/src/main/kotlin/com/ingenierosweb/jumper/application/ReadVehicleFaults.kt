package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class VehicleFaultReadResult(val report: FaultReport, val communicationFailure: Exception? = null)

/** Combines compatible readers without waiting for a parked engine to start. */
class ReadVehicleFaults {
    suspend fun execute(
        profile: VehicleProfile,
        utc: String,
        prepareManufacturer: suspend () -> EngineSessionResult,
        onProgress: (FaultScanProgress) -> Unit = {},
        dialect: ObdDialect = ObdDialect.CLASSIC,
        expectedEcu: String? = null,
        exchange: suspend (String) -> String,
    ): VehicleFaultReadResult {
        val total = if (profile == VehicleProfile.JUMPER_DCU102) 5 else 4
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
        var report = ReadObdFaults().execute(utc, onProgress = { completed, _, current ->
            onProgress(FaultScanProgress(completed, total, current))
        }, exchange = ::query)
        if (profile == VehicleProfile.JUMPER_DCU102) {
            onProgress(FaultScanProgress(4, total, "Comprobando lectura específica del motor"))
            val category = if (failure != null) {
                FaultCategory(FaultKind.MANUFACTURER, FaultStatus.ERROR, emptyList(), "No se consultó: se perdió la comunicación")
            } else try {
                currentCoroutineContext().ensureActive()
                val engine = prepareManufacturer()
                if (engine.ready) {
                    onProgress(FaultScanProgress(4, total, "Motor DCU102 (1800FF00)"))
                    Dcu102FaultProtocol.faults(query("1800FF00"))
                } else FaultCategory(FaultKind.MANUFACTURER,
                    if (engine.status == EngineSessionStatus.REJECTED) FaultStatus.UNSUPPORTED else FaultStatus.NO_DATA,
                    emptyList(), if (engine.status == EngineSessionStatus.REJECTED)
                        "La ECU rechazó la sesión y no confirmó una lectura compatible"
                    else "No hay respuesta válida del motor; vuelve a leer con el contacto puesto")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failure = error
                FaultCategory(FaultKind.MANUFACTURER, FaultStatus.ERROR, emptyList(), "Lectura específica incompleta: ${error.message.orEmpty().take(120)}")
            }
            report = report.copy(categories = report.categories + category)
            onProgress(FaultScanProgress(total, total, "Consulta terminada; revisa las categorías disponibles"))
        }
        return VehicleFaultReadResult(report, failure)
    }
}
