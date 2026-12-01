package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class ReadEcuIdentification {
    suspend fun execute(vehicleProfile: VehicleProfile, utc: String,
        request: suspend (String) -> String, onProgress: (String) -> Unit = {}): EcuIdentificationReport {
        val attempted = mutableListOf<String>()
        val fields = mutableListOf<EcuIdentificationField>()
        var busUnavailable = false
        suspend fun exchange(command: String): String {
            currentCoroutineContext().ensureActive()
            attempted += command
            val response = request(command)
            val lines = response.uppercase(java.util.Locale.ROOT).replace('>', '\n').split('\r', '\n').map { it.trim() }
            if (lines.any { it in transportFailures }) throw IllegalStateException("El adaptador no completó la identificación ECU: $command")
            if (lines.any { it in unavailableBusResponses }) busUnavailable = true
            return response
        }
        suspend fun read(command: String) {
            onProgress("Leyendo identificación ECU: $command")
            fields += EcuIdentificationProtocol.fields(command, exchange(command), vehicleProfile)
        }
        for (command in EcuIdentificationProtocol.standardCommands) {
            read(command)
            if (busUnavailable) break
        }
        currentCoroutineContext().ensureActive()
        return EcuIdentificationReport(utc, fields.toList(), attempted.toList())
    }

    private companion object {
        val transportFailures = setOf("STOPPED", "DATA ERROR", "BUFFER FULL", "LV RESET")
        val unavailableBusResponses = setOf("BUS INIT: ERROR", "BUS INIT: ...ERROR", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR")
    }
}
