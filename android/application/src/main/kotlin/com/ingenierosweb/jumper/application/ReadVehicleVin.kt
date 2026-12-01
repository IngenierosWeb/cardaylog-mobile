package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

data class VinReadResult(
    val vins: Set<String>,
    val source: VinSource?,
    val attempted: List<String>,
    val reason: String? = null,
    val ecuResponded: Boolean = false,
)

/** A bounded, read-only identity lookup. Only this owner restores the adapter configuration. */
class ReadVehicleVin {
    suspend fun execute(
        protocol: ObdProtocol,
        onProgress: (String) -> Unit = {},
        setAccess: (VinAccess) -> Unit = {},
        exchange: suspend (String) -> String,
    ): VinReadResult {
        val attempted = mutableListOf<String>()
        val responses = mutableListOf<String>()
        var healthy = true
        var ecuResponded = false
        var restoreRequired = false
        suspend fun request(command: String): String {
            currentCoroutineContext().ensureActive()
            attempted += command
            val answer = try { exchange(command) } catch (failure: Throwable) {
                // An incomplete or failed transport exchange poisons the stream, even if its
                // exception is not one of the known timeout/cancellation types.
                healthy = false
                throw failure
            }
            if (!command.startsWith("AT") && VinReadProtocol.hasEcuResponse(answer)) ecuResponded = true
            return answer
        }
        fun result(vins: Set<String> = emptySet(), source: VinSource? = null, reason: String? = null) =
            VinReadResult(vins, source, attempted, reason, ecuResponded || vins.isNotEmpty())
        suspend fun lookup(command: String, access: VinAccess, source: VinSource, expectedEcu: String? = null): VinReadResult? {
            val answer = request(command)
            responses += answer
            val vins = if (command == "0902") StandardObdProtocol.vins(answer, expectedEcu)
                else VinReadProtocol.vins(command, answer, access, expectedEcu)
            return vins.takeIf { it.isNotEmpty() }?.let { result(it, source) }
        }
        suspend fun configure(command: String): Boolean = adapterAccepted(command, request(command))

        try {
            setAccess(VinAccess.STANDARD)
            onProgress("Buscando VIN en OBD estándar (09 02)")
            lookup("0902", VinAccess.STANDARD, VinSource.STANDARD_OBD)?.let { return it }
            onProgress("Buscando VIN por identificación del vehículo")
            lookup("22F190", VinAccess.STANDARD, VinSource.UDS_F190)?.let { return it }
            if (protocol in kLineProtocols) {
                lookup("1A90", VinAccess.STANDARD, VinSource.KWP_IDENTIFICATION)?.let { return it }
            }
            if (protocol in canProtocols) {
                responses += request("0100")
                val targets = VinReadProtocol.physicalCanTargets(protocol, responses)
                for ((ecu, header) in targets) {
                    onProgress("Buscando VIN en la ECU CAN $ecu")
                    setAccess(VinAccess.CAN_PHYSICAL)
                    restoreRequired = true
                    if (!configure(header)) continue
                    lookup("0902", VinAccess.CAN_PHYSICAL, VinSource.STANDARD_OBD, ecu)?.let { return it }
                    lookup("22F190", VinAccess.CAN_PHYSICAL, VinSource.UDS_F190, ecu)?.let { return it }
                }
                setAccess(VinAccess.STANDARD)
            }
            if (protocol in setOf(ObdProtocol.KWP_FAST, ObdProtocol.KWP_SLOW)) {
                responses += request("0100")
                for ((ecu, header) in VinReadProtocol.physicalKwpTargets(protocol, responses)) {
                    onProgress("Buscando VIN en la ECU KWP $ecu")
                    setAccess(VinAccess.KWP_PHYSICAL)
                    restoreRequired = true
                    if (!configure(header)) continue
                    lookup("1A90", VinAccess.KWP_PHYSICAL, VinSource.KWP_IDENTIFICATION, ecu)?.let { return it }
                    lookup("22F190", VinAccess.KWP_PHYSICAL, VinSource.UDS_F190, ecu)?.let { return it }
                }
                setAccess(VinAccess.STANDARD)
            }
            return result(reason = "No se ha recibido un VIN válido en esta búsqueda")
        } catch (cancelled: CancellationException) {
            healthy = false
            throw cancelled
        } finally {
            if (restoreRequired && healthy && currentCoroutineContext().isActive) {
                onProgress("Restaurando la conexión OBD del motor")
                setAccess(VinAccess.STANDARD)
                for (command in StandardObdProtocol.initialization(protocol)) {
                    if (!configure(command)) throw IllegalStateException("No se pudo restaurar OBD: $command")
                }
            }
            setAccess(VinAccess.STANDARD)
        }
    }

    private fun adapterAccepted(command: String, response: String): Boolean {
        val lines = response.replace('>', '\n').split('\r', '\n')
            .map { it.trim().uppercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        if (lines.any { it in adapterFailures }) return false
        return if (command == "ATZ") StandardObdProtocol.matches(command, response) else "OK" in lines
    }

    private companion object {
        val canProtocols = setOf(ObdProtocol.CAN11_500, ObdProtocol.CAN11_250, ObdProtocol.CAN29_500, ObdProtocol.CAN29_250)
        val kLineProtocols = setOf(ObdProtocol.KWP_FAST, ObdProtocol.KWP_SLOW, ObdProtocol.ISO9141)
        val adapterFailures = setOf("?", "ERROR", "NO DATA", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR",
            "BUS INIT: ERROR", "BUS INIT: ...ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET")
    }
}
