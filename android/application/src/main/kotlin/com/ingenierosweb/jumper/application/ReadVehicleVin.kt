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
        profile: VehicleProfile,
        protocol: ObdProtocol,
        onProgress: (String) -> Unit = {},
        setAccess: (VinAccess) -> Unit = {},
        exchange: suspend (String) -> String,
    ): VinReadResult {
        val attempted = mutableListOf<String>()
        val responses = mutableListOf<String>()
        var healthy = true
        var ecuResponded = false
        val jumper = profile == VehicleProfile.JUMPER_DCU102
        var restoreRequired = jumper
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
            if (!jumper && protocol in setOf(ObdProtocol.KWP_FAST, ObdProtocol.KWP_SLOW)) {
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
            if (!jumper) return result(reason = "No se ha recibido un VIN válido en esta búsqueda")
            if (protocol != ObdProtocol.KWP_FAST) {
                onProgress("Lectura NBC no compatible con el protocolo seleccionado")
                return result(reason = "NBC X250 requiere el perfil Jumper DCU102 con KWP rápida")
            }

            setAccess(VinAccess.DCU102_ENGINE)
            onProgress("Comprobando identidad del motor DCU102")
            if (!configure("ATSH8110F1")) return result(reason = "El adaptador rechazó la cabecera del motor")
            onProgress("Buscando VIN directamente en el motor DCU102")
            lookup("1A90", VinAccess.DCU102_ENGINE, VinSource.KWP_IDENTIFICATION)?.let { return it }
            lookup("22F190", VinAccess.DCU102_ENGINE, VinSource.UDS_F190)?.let { return it }
            val engineSession = request("1081")
            val engineReady = VinReadProtocol.isEngineSessionReady(engineSession)
            // This verified DCU102 variant rejects normal-session selection but still
            // permits read-only identification. Only its fingerprint may be read next.
            val fingerprintOnly = !engineReady && VinReadProtocol.negativeResponseCode(
                "1081", engineSession, VinAccess.DCU102_ENGINE) == 0x31
            if (!engineReady && !fingerprintOnly) {
                return result(reason = "El motor no confirmó la sesión de identificación")
            }
            if (!fingerprintOnly) {
                lookup("1A90", VinAccess.DCU102_ENGINE, VinSource.KWP_IDENTIFICATION)?.let { return it }
                lookup("22F190", VinAccess.DCU102_ENGINE, VinSource.UDS_F190)?.let { return it }
            }
            val primaryReference = VinReadProtocol.engineReference(request("1A91"))
            // Captured DCU102 replies expose this same reference through local identifier 91.
            // A different positive reference is contradictory, never replaced by the fallback.
            val reference = primaryReference ?: VinReadProtocol.engineReference(request("2191"), "2191")
            if (!VinReadProtocol.isKnownDcu102(reference)) {
                return result(reason = "Referencia DCU102 no compatible o no verificada; lectura NBC no autorizada")
            }
            setAccess(VinAccess.NBC_X250)
            onProgress("Buscando VIN en la centralita de carrocería NBC X250")
            for (command in VinReadProtocol.nbcInitialization) {
                if (!configure(command)) return result(reason = "El adaptador rechazó la configuración NBC: $command")
            }
            val ready = request("1081")
            if (!VinReadProtocol.isNbcSessionReady(ready)) return result(reason = "NBC no confirmó la sesión de identificación")
            return lookup("2190", VinAccess.NBC_X250, VinSource.NBC_X250)
                ?: result(reason = "NBC no devolvió un VIN completo y válido")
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
