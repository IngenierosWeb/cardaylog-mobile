package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.domain.*
import com.ingenierosweb.jumper.presentation.atoms.localDateLabel
import com.ingenierosweb.jumper.presentation.molecules.Disclosure
import com.ingenierosweb.jumper.presentation.molecules.InfoLine

@Composable internal fun FordModulesPanel(state: AppState) {
    val report = state.fordModuleReport
    if (report == null && !state.fordModulesBusy && state.fordModulesError == null) return
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
    Text("Módulos Ford Fiesta", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    Text("Vehículo: ${state.activeVehicle?.name ?: "sin identificar"}", style = MaterialTheme.typography.bodySmall)
    if (state.fordModulesBusy) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
        Text("Consultando módulos automáticamente…")
    }
    state.fordModulesError?.let { Text(it, Modifier.padding(vertical = 8.dp)) }
    if (report == null) return
    Text("Lectura guardada · ${localDateLabel(report.utc)}", style = MaterialTheme.typography.bodySmall)
    Text("${report.modules.size} módulos del perfil · ${report.modules.count { it.ecuResponded }} con respuesta",
        Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
    Text("Se muestran los destinos previstos y el resultado obtenido. Sin respuesta o sin compatibilidad no significa ausente.",
        style = MaterialTheme.typography.bodySmall)
    report.modules.forEach { module ->
        OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(module.target.label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(fordModuleResponseLabel(module), style = MaterialTheme.typography.bodyMedium)
                InfoLine("Averías", fordModuleFaultLabel(module))
                if (module.target.id == "IPC") InfoLine("Lista de códigos", fordIpcListLabel(module))
                module.identityFields.forEach { (key, value) -> InfoLine(fordIdentityLabel(key), value) }
                module.codes.forEach { code ->
                    Text("${code.code} · ${code.description}", Modifier.padding(top = 8.dp))
                }
                Disclosure("Detalles técnicos de ${module.target.label}") {
                    Text("Protocolo: ${module.target.protocol.label} · destino ${module.target.requestHeader} · respuesta esperada ${module.target.responseEcu}",
                        style = MaterialTheme.typography.bodySmall)
                    module.reads.forEach { read ->
                        Text("${read.command} · ${read.status.name} · ${read.message}", style = MaterialTheme.typography.bodySmall)
                        read.negativeResponseCode?.let { Text("Respuesta negativa: 0x${it.toString(16).uppercase()}", style = MaterialTheme.typography.bodySmall) }
                        if (read.rawResponse.isNotBlank()) Text(read.rawResponse, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

internal fun fordIpcListLabel(module: FordModuleResult): String {
    val read = module.reads.lastOrNull { it.command in FordIpcFaultProtocol.commands }
        ?: return "No consultada en este informe"
    return when (read.status) {
        FaultStatus.OK -> if (read.faultCount == null) "Lectura incompleta; lista no confirmada"
            else if (module.faultCount == null) "Lista recibida; no coincide con el contador"
            else "Leída · ${read.faultCount} códigos almacenados"
        FaultStatus.NO_DATA -> "Sin respuesta; no acredita una lista vacía"
        FaultStatus.UNSUPPORTED -> "Consulta no compatible o sin estados suficientes"
        FaultStatus.ERROR -> "Lectura incompleta; lista no confirmada"
    }
}

internal fun fordModuleResponseLabel(module: FordModuleResult): String = when {
    module.ecuResponded -> "Módulo con respuesta"
    module.status == FaultStatus.UNSUPPORTED -> "Consulta no compatible con el adaptador o el módulo"
    module.status == FaultStatus.ERROR -> "Consulta incompleta por error"
    else -> "Sin respuesta en esta lectura"
}

internal fun fordModuleFaultLabel(module: FordModuleResult): String = when {
    module.ecuResponded && module.faultCount != null -> if (module.faultCount == 0) "0 confirmadas en esta lectura"
        else "${module.faultCount} comunicadas" + if (module.codes.isEmpty()) " · códigos sin decodificar" else ""
    module.codes.isNotEmpty() -> "${module.codes.size} códigos recibidos · total no confirmado"
    else -> "Sin lectura confirmada"
}

private fun fordIdentityLabel(key: String): String = when (key.lowercase()) {
    "vin" -> "VIN recibido"
    "hardware", "hardware_number", "hardware_reference" -> "Referencia de hardware"
    "software", "software_number", "software_reference" -> "Referencia de software"
    "part_number", "partnumber", "reference" -> "Referencia del módulo"
    "serial", "serial_number" -> "Número de serie"
    "calibration", "calibration_id" -> "Calibración"
    "odometer", "odometer_km" -> "Odómetro comunicado"
    else -> key.replace('_', ' ').replaceFirstChar { it.uppercase() }
}
