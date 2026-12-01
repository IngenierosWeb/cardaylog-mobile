package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

class ReadEcuIdentification {
    suspend fun execute(vehicleProfile: VehicleProfile, protocol: ObdProtocol, utc: String,
        request: suspend (String) -> String, onProgress: (String) -> Unit = {}): EcuIdentificationReport {
        val attempted = mutableListOf<String>()
        val fields = mutableListOf<EcuIdentificationField>()
        var healthy = true
        var restoreHeader = false
        var busUnavailable = false
        suspend fun exchange(command: String): String {
            currentCoroutineContext().ensureActive()
            attempted += command
            try {
                val response = request(command)
                val lines = response.uppercase(java.util.Locale.ROOT).replace('>', '\n').split('\r', '\n').map { it.trim() }
                if (lines.any { it in transportFailures }) throw IllegalStateException("El adaptador no completó la identificación ECU: $command")
                if (lines.any { it in unavailableBusResponses }) busUnavailable = true
                return response
            } catch (failure: Throwable) { healthy = false; throw failure }
        }
        suspend fun read(command: String) {
            onProgress("Leyendo identificación ECU: $command")
            fields += EcuIdentificationProtocol.fields(command, exchange(command), vehicleProfile)
        }
        fun accepted(response: String) = response.replace('>', '\n').split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() } == listOf("OK")
        try {
            for (command in EcuIdentificationProtocol.standardCommands) {
                read(command)
                if (busUnavailable) break
            }
            if (!busUnavailable && vehicleProfile == VehicleProfile.JUMPER_DCU102 && protocol == ObdProtocol.KWP_FAST) {
                restoreHeader = true
                if (accepted(exchange("ATSH8110F1"))) {
                    for (command in EcuIdentificationProtocol.dcuCommands) {
                        read(command)
                        if (busUnavailable) break
                    }
                }
            }
        } catch (cancelled: CancellationException) { healthy = false; throw cancelled }
        finally {
            if (restoreHeader && healthy && currentCoroutineContext().isActive) {
                onProgress("Restaurando cabecera OBD")
                if (!accepted(exchange(protocol.header))) throw IllegalStateException("No se pudo restaurar la cabecera OBD")
            }
        }
        currentCoroutineContext().ensureActive()
        return EcuIdentificationReport(utc, fields.toList(), attempted.toList())
    }

    private companion object {
        val transportFailures = setOf("STOPPED", "DATA ERROR", "BUFFER FULL", "LV RESET")
        val unavailableBusResponses = setOf("BUS INIT: ERROR", "BUS INIT: ...ERROR", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR")
    }
}
