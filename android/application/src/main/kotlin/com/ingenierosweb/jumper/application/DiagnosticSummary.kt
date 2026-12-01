package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import java.util.Locale

data class DiagnosticSummary(
    val faults: List<FaultInterpretation>,
    val partial: Boolean,
    val message: String,
) {
    val uniqueCount: Int get() = faults.size
    val currentCount: Int get() = faults.count { it.state == FaultState.CURRENT }
    val confirmedCount: Int get() = faults.count { it.state == FaultState.CONFIRMED }
    val pendingCount: Int get() = faults.count { it.state == FaultState.PENDING }
    val historyCount: Int get() = faults.count { it.state == FaultState.HISTORY }
    val incompleteCount: Int get() = faults.count { it.state == FaultState.TEST_INCOMPLETE }
    val unknownCount: Int get() = faults.count { it.state == FaultState.UNKNOWN }

    companion object {
        fun from(report: FaultReport, profile: VehicleProfile = VehicleProfile.STANDARD): DiagnosticSummary {
            val faults = report.categories.flatMap { category -> category.codes.map { code ->
                Triple("${code.ecu.uppercase(Locale.ROOT)}:${(code.rawDtc ?: code.code).uppercase(Locale.ROOT)}", category.status,
                    FaultInterpreter.interpret(code.copy(statusAvailability = code.statusAvailability ?: category.statusAvailability), category.kind, profile))
            } }.groupBy { it.first }.values.map { records ->
                // A valid repeated reading takes precedence; retain codes even in a damaged category.
                val valid = records.filter { it.second == FaultStatus.OK }
                if (valid.isNotEmpty()) valid.minBy { it.third.state.ordinal }.third
                else records.first().third.copy(
                    state = FaultState.UNKNOWN,
                    statusLabel = "Estado no determinado",
                    explanation = "No se interpreta el estado porque la respuesta está incompleta o es contradictoria.",
                    priorityLabel = "Completar la lectura",
                    nextStep = "Repite la consulta para obtener una respuesta válida antes de interpretar el estado del código.",
                    details = records.first().third.details + "No se interpreta el estado porque la respuesta está incompleta o es contradictoria.",
                )
            }.sortedWith(compareBy<FaultInterpretation> { it.state.ordinal }.thenBy { it.ecu }.thenBy { it.codeDisplay })
            val partial = report.categories.isEmpty() || report.categories.any { it.status != FaultStatus.OK }
            val scope = if (partial) "Lectura parcial." else "Resultado de las centralitas consultadas."
            val message = if (faults.isEmpty()) "$scope No se recibieron códigos en las respuestas válidas; no descarta fallos en otras centralitas."
                else {
                    val counts = listOf(
                        "${faults.count { it.state == FaultState.CURRENT }} fallos actuales marcados",
                        "${faults.count { it.state == FaultState.CONFIRMED }} confirmados",
                        "${faults.count { it.state == FaultState.PENDING }} pendientes",
                        "${faults.count { it.state == FaultState.HISTORY }} históricos",
                        "${faults.count { it.state == FaultState.TEST_INCOMPLETE }} pruebas incompletas",
                        "${faults.count { it.state == FaultState.UNKNOWN }} estados sin determinar",
                    )
                    "$scope ${counts.joinToString(" · ")}. Solo refleja las respuestas disponibles."
                }
            return DiagnosticSummary(faults, partial, message)
        }
    }
}
