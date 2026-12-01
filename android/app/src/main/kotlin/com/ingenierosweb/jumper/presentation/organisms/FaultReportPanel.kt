package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.DiagnosticSummary
import com.ingenierosweb.jumper.domain.FaultState
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.ingenierosweb.jumper.application.AppOperation
import com.ingenierosweb.jumper.presentation.molecules.*
import com.ingenierosweb.jumper.domain.FaultStatus
import com.ingenierosweb.jumper.domain.VehicleProfile
import com.ingenierosweb.jumper.presentation.molecules.InfoLine
import com.ingenierosweb.jumper.presentation.atoms.localDateLabel

@Composable internal fun FaultReportPanel(state: AppState, onScan: () -> Unit, onDisconnect: () -> Unit) {
    Text("Averías del vehículo", style = MaterialTheme.typography.titleLarge)
    Text(state.activeVehicle?.name ?: "Selecciona un vehículo", style = MaterialTheme.typography.titleMedium)
    state.activeVehicle?.let { vehicle ->
        Text(listOf(vehicle.make, vehicle.model, vehicle.year).filter(String::isNotBlank).joinToString(" · ")
            .ifBlank { "Completa marca, modelo y año en Garaje para contextualizar la lectura." },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Disclosure("alcance de la lectura") { Text(if (state.activeVehicle?.profile == VehicleProfile.JUMPER_DCU102)
        "Lectura de solo lectura: OBD de motor/emisiones y datos DCU102 del fabricante cuando estén disponibles. No cubre necesariamente ABS, airbag o carrocería. Un código orienta la revisión; no es un diagnóstico mecánico definitivo."
        else "Consulta automática OBD o UDS según el protocolo detectado. Se consultan las direcciones que responden; no acredita cobertura completa de ABS, airbag o carrocería. Un código orienta la revisión; no es un diagnóstico mecánico definitivo.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    val busy = state.faultsBusy || AppOperation.SCAN_FAULTS in state.operations
    AsyncActionButton(if (state.faultReport == null) "Leer averías" else "Actualizar lectura", "Leyendo averías…", busy, onScan,
        Modifier.fillMaxWidth().padding(vertical = 12.dp), enabled = state.identityConfirmed && state.connectionStatus.canReadFaults && !state.demo)
    if (busy) {
        Text("Lectura en curso", style = MaterialTheme.typography.titleMedium)
        val progress = state.faultScanProgress
        if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
            Text("${progress.completed}/${progress.total} · ${progress.current}", style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onDisconnect, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancelar lectura y desconectar") }
    }
    if (!state.identityConfirmed) Text("Conecta y confirma el vehículo en Garaje para leer averías.", style = MaterialTheme.typography.bodySmall)
    else if (!state.connectionStatus.canReadFaults && !busy) Text("Espera a que termine la conexión para iniciar otra lectura.", style = MaterialTheme.typography.bodySmall)
    val report = state.faultReport
    if (report == null) {
        Text("Todavía no hay una lectura de averías para este vehículo.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
    Text("Última lectura guardada", style = MaterialTheme.typography.titleMedium)
    Text(localDateLabel(report.utc), style = MaterialTheme.typography.bodyMedium)
    if (busy) Text("Este informe corresponde a una lectura anterior. La consulta en curso todavía no ha terminado.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    val summary = DiagnosticSummary.from(report, state.activeVehicle?.profile ?: VehicleProfile.STANDARD)
    Text("Resumen de la lectura", Modifier.padding(top = 16.dp).semantics { heading() },
        style = MaterialTheme.typography.titleLarge)
    Text(summary.message, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
    FaultCounts(summary.faults)
    Text("Cobertura parcial: solo se informa de las centralitas y consultas que han respondido. No permite descartar fallos en el resto del vehículo.",
        Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (summary.partial) Text(if (report.categories.any { it.status in setOf(FaultStatus.ERROR, FaultStatus.NO_DATA) })
        "Hay consultas sin resultado válido. Actualiza la lectura para volver a intentarlo."
        else "Este vehículo no ofrece algunas de las lecturas consultadas.",
        Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium)
    report.categories.filter { it.status != FaultStatus.OK }.forEach { category ->
        val target = category.ecu?.let { "${diagnosticEcuName(state, it)} · $it" } ?: category.kind.label
        InfoLine(target, when (category.status) {
            FaultStatus.UNSUPPORTED -> "La centralita no ofrece esta lectura"
            FaultStatus.NO_DATA -> "No ha respondido a esta consulta"
            else -> "Lectura incompleta; resultado no interpretable"
        })
    }
    InfoLine("Testigo MIL", when (report.milOn) { true -> "Encendido"; false -> "Apagado"; null -> "No disponible" })
    summary.faults.groupBy { it.ecu }.forEach { (ecu, faults) ->
        HorizontalDivider(Modifier.padding(vertical = 16.dp))
        Text(diagnosticEcuName(state, ecu), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text("ECU ${ecu.ifBlank { "sin dirección identificada" }}", style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        FaultCounts(faults)
        faults.filter { it.state != FaultState.TEST_INCOMPLETE }.forEach { FaultInterpretationLine(it) }
        val incomplete = faults.filter { it.state == FaultState.TEST_INCOMPLETE }
        if (incomplete.isNotEmpty()) {
            Text("Las pruebas incompletas no equivalen a averías activas.", Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium)
            Disclosure("Pruebas incompletas (${incomplete.size})") {
                incomplete.forEach { FaultInterpretationLine(it) }
            }
        }
    }
    Disclosure("Detalle técnico") {
        InfoLine("Contador OBD de emisiones", report.reportedCount?.toString() ?: "No disponible")
        Text("El contador de emisiones puede diferir de los códigos específicos de fabricante.", style = MaterialTheme.typography.bodySmall)
        report.categories.forEach { category ->
            Text(category.kind.label, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
            Text("ECU: ${category.ecu ?: "según respuesta"} · ${category.codes.size} registros", style = MaterialTheme.typography.bodySmall)
            Text(when (category.status) {
                FaultStatus.OK -> if (category.codes.isEmpty()) "Consulta correcta · sin códigos" else "Consulta correcta"
                FaultStatus.NO_DATA -> "Sin respuesta de datos · no equivale a cero averías"
                FaultStatus.UNSUPPORTED -> "Consulta no compatible"
                FaultStatus.ERROR -> "Error o respuesta incompleta"
            }, style = MaterialTheme.typography.bodySmall)
            if (category.message.isNotBlank()) Text(category.message, style = MaterialTheme.typography.bodySmall)
            category.sourceCommand?.let { Text("Consulta: $it", style = MaterialTheme.typography.bodySmall) }
            category.negativeResponseCode?.let { Text("Respuesta negativa: 0x%02X".format(it), style = MaterialTheme.typography.bodySmall) }
            category.statusAvailability?.let { Text("Máscara de estados: 0x%02X".format(it), style = MaterialTheme.typography.bodySmall) }
            category.codes.forEach { code ->
                Text("${code.ecu} · ${code.code} · ${code.description}", style = MaterialTheme.typography.bodySmall)
                code.sourceCommand?.let { Text("Origen: $it", style = MaterialTheme.typography.bodySmall) }
                code.rawDtc?.let { Text("Código original: $it", style = MaterialTheme.typography.bodySmall) }
                code.statusByte?.let { Text("Estado: 0x%02X".format(it), style = MaterialTheme.typography.bodySmall) }
                code.statusAvailability?.let { Text("Estados disponibles: 0x%02X".format(it), style = MaterialTheme.typography.bodySmall) }
                code.dtcFormat?.let { Text("Formato DTC: 0x%02X".format(it), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
