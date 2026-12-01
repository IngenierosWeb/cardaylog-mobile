package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale

/** Bounded read-only discovery: classic negotiation plus explicit transports for UDS-only ECUs. */
class DetectObdProtocol {
    suspend fun execute(
        onProgress: (String) -> Unit = {},
        preferredProtocol: ObdProtocol? = null,
        startAfter: ObdProtocol? = null,
        onCandidateStarted: (ObdProtocol) -> Unit = {},
        exchange: suspend (String) -> String,
    ): ObdProtocolDetectionResult {
        suspend fun request(command: String): String {
            currentCoroutineContext().ensureActive()
            val answer = exchange(command)
            currentCoroutineContext().ensureActive()
            return answer
        }
        fun accepted(command: String, response: String): Boolean {
            val lines = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n')
                .map(String::trim).filter { it.isNotEmpty() && it != command }
            return if (command == "ATZ") lines.size == 1 &&
                lines.single().matches(Regex("(?:ELM327\\b|STN[0-9]+\\b|OPENDIAG\\b).*"))
                else lines == listOf("OK")
        }
        onProgress("Preparando la búsqueda automática del vehículo")
        for (command in StandardObdProtocol.initialization(ObdProtocol.AUTO)) {
            if (!accepted(command, request(command))) return ObdProtocolDetectionResult(
                ProtocolDetectionStatus.ADAPTER_UNSUPPORTED, detail = "El adaptador rechazó $command; no se pudo preparar la búsqueda")
        }

        suspend fun probe(protocol: ObdProtocol): ObdProtocolDetectionResult? {
            onProgress("Probando ${protocol.label}: identificación y datos compatibles")
            for (command in listOf(protocol.command, protocol.header)) {
                if (!accepted(command, request(command))) return null
            }
            val classic = request("0100")
            val detected = ObdProtocolDetection.parse(classic, protocol.command.takeLast(1))
            if (detected.status == ProtocolDetectionStatus.DETECTED) return detected.copy(source = "${protocol.command} / 0100 verificado")
            if (protocol !in setOf(ObdProtocol.CAN11_500, ObdProtocol.CAN29_500, ObdProtocol.CAN11_250, ObdProtocol.CAN29_250)) return null
            val capabilities = request("22F400")
            val standard = ObdDataProtocol.standardResponse("0100", capabilities, ObdDialect.UDS)
            if (ObdDataProtocol.responseCompatible(protocol, capabilities) && StandardObdProtocol.hasData("0100", standard))
                return ObdProtocolDetectionResult(ProtocolDetectionStatus.DETECTED, protocol,
                    source = "${protocol.command} / 22F400 verificado", detail = "Datos OBD sobre UDS disponibles · ${protocol.label}", dialect = ObdDialect.UDS)
            val vin = request("22F190")
            if (ObdDataProtocol.responseCompatible(protocol, vin) && VinReadProtocol.vins("22F190", vin, VinAccess.STANDARD).size == 1)
                return ObdProtocolDetectionResult(ProtocolDetectionStatus.DETECTED, protocol,
                    source = "${protocol.command} / VIN UDS F190", detail = "Vehículo identificado por UDS; datos del motor pendientes de compatibilidad",
                    dialect = ObdDialect.UDS, identityOnly = true)
            return null
        }

        var automaticConfigured = true
        for (candidate in ObdDiscoveryPlan.candidates(preferredProtocol, startAfter)) {
            currentCoroutineContext().ensureActive()
            onCandidateStarted(candidate)
            if (candidate != ObdProtocol.AUTO) {
                probe(candidate)?.let { return it }
                automaticConfigured = false
                continue
            }
            if (!automaticConfigured && !accepted("ATSP0", request("ATSP0"))) return ObdProtocolDetectionResult(
                ProtocolDetectionStatus.ADAPTER_UNSUPPORTED, detail = "El adaptador rechazó reiniciar la búsqueda automática")
            onProgress("Buscando respuesta OBD clásica")
            val ecu = request("0100")
            val initial = ObdProtocolDetection.parse(ecu, request("ATDPN"))
            if (initial.status == ProtocolDetectionStatus.DETECTED) return initial
            // Invalid bytes or a broken adapter are not evidence that a different bus should be tried.
            if (initial.status != ProtocolDetectionStatus.NO_ECU) return initial
        }
        return ObdProtocolDetectionResult(ProtocolDetectionStatus.NO_ECU,
            detail = "Sin respuesta compatible tras probar identificación OBD y UDS. No se ha confirmado el vehículo ni el estado del motor.")
    }
}
