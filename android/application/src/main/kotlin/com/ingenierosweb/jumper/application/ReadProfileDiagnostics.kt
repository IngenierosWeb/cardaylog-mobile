package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class ProfileDiagnosticModule(val target: ModuleHistoryTarget, val protocol: ObdProtocol, val ecu: String,
    val requestEcu: String, val reads: List<ProfileDiagnosticRead>, val directRead: Boolean = false,
    val serialRoute: ProfileRoute? = null)

data class ProfileScanResult(val report: ModuleHistoryReport, val transportError: Exception?)

class ReadProfileDiagnostics(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    suspend fun execute(modules: List<ProfileDiagnosticModule>, utc: String, protocol: ObdProtocol, observed: Set<String>,
        authorized: () -> Boolean,
        onProgress: (String) -> Unit,
        request: suspend (ProfileDiagnosticRead, ProfileRoute, String, Long) -> String?,
    ): ProfileScanResult {
        val deadline = nowMs() + 120_000L
        val results = mutableListOf<ModuleHistoryResult>()
        var failure: Exception? = null
        val ordered = modules.sortedBy { it.serialRoute != null }
        for (module in ordered) {
            currentCoroutineContext().ensureActive()
            check(authorized()) { "Ha cambiado la cuenta o la conexión del vehículo" }
            val serial = module.serialRoute?.takeIf { module.protocol == ObdProtocol.ISO9141 &&
                protocol in setOf(ObdProtocol.CAN11_500, ObdProtocol.CAN11_250, ObdProtocol.ISO9141) }
            val route = serial ?: ProfileRoute.forObservedEcu(protocol, module.ecu, module.requestEcu, observed)
                ?: if (module.directRead) ProfileRoute.forAssignedCanModule(protocol, module.ecu, module.requestEcu) else null
            val reason = when {
                module.protocol != protocol && serial == null -> "El módulo usa otro transporte"
                route == null && module.ecu !in observed -> "Dirección sin respuesta observada en esta conexión"
                route == null -> "Transporte físico no compatible"
                module.reads.isEmpty() -> "Sin operaciones de lectura compatibles"
                else -> null
            }
            val reads = mutableListOf<ModuleHistoryRead>()
            if (reason != null) {
                reads += ModuleHistoryRead("Disponibilidad", FaultStatus.UNSUPPORTED, message = reason)
            } else for (read in module.reads) {
                currentCoroutineContext().ensureActive()
                check(authorized()) { "Ha cambiado la cuenta o la conexión del vehículo" }
                val remainingMs = deadline - nowMs()
                if (remainingMs <= 0) {
                    reads += ModuleHistoryRead(read.command, FaultStatus.NO_DATA, message = "Tiempo total de diagnóstico agotado")
                    break
                }
                onProgress("${module.target.label} · ${read.label}")
                try {
                    val response = request(read, checkNotNull(route), module.ecu, remainingMs)
                    check(authorized()) { "Ha cambiado la autorización del diagnóstico" }
                    reads += response?.let { read.decode(it, module.ecu) }
                        ?: ModuleHistoryRead(read.command, FaultStatus.UNSUPPORTED, message = "Dirección de lectura no disponible")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    reads += ModuleHistoryRead(read.command, FaultStatus.ERROR, message = "Comunicación interrumpida")
                    failure = error
                    break
                }
            }
            results += ModuleHistoryResult(module.target, reads)
            if (failure != null) {
                ordered.drop(results.size).forEach { pending -> results += ModuleHistoryResult(pending.target, listOf(
                    ModuleHistoryRead("Disponibilidad", FaultStatus.NO_DATA, message = "Pendiente tras el corte de comunicación"))) }
                break
            }
        }
        return ProfileScanResult(ModuleHistoryReport(utc, results), failure)
    }
}
