package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale

data class DetectedEcuIdentificationResult(val report: EcuIdentificationReport, val communicationFailure: Exception?)

class ReadDetectedEcuIdentification {
    suspend fun execute(
        utc: String,
        protocol: ObdProtocol,
        ecus: List<String>,
        onProgress: (completed: Int, total: Int, detail: String) -> Unit = { _, _, _ -> },
        exchange: suspend (targetHeader: String, command: String) -> String,
    ): DetectedEcuIdentificationResult {
        val targets = ecus.map { it.uppercase(Locale.ROOT) }.distinct().mapNotNull { ecu ->
            UdsFaultProtocol.requestHeader(ecu, protocol)?.let { ecu to it }
        }.take(32)
        val fields = mutableListOf<EcuIdentificationField>()
        val attempted = mutableListOf<String>()
        val total = targets.size * UdsEcuIdentityProtocol.commands.size
        for ((ecu, header) in targets) {
            for (command in UdsEcuIdentityProtocol.commands) {
                currentCoroutineContext().ensureActive()
                onProgress(attempted.size, total, "Identificación ECU $ecu ($command)")
                attempted += command
                try {
                    fields += UdsEcuIdentityProtocol.fields(command, exchange(header, command), ecu)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    return DetectedEcuIdentificationResult(EcuIdentificationReport(utc, fields.toList(), attempted.toList()), error)
                }
            }
        }
        onProgress(total, total, "Identificación UDS terminada")
        return DetectedEcuIdentificationResult(EcuIdentificationReport(utc, fields.toList(), attempted.toList()), null)
    }
}
