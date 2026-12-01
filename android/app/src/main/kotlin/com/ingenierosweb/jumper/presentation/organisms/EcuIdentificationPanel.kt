package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.presentation.atoms.localDateLabel
import com.ingenierosweb.jumper.presentation.molecules.Disclosure
import com.ingenierosweb.jumper.presentation.molecules.InfoLine
import com.ingenierosweb.jumper.domain.EcuIdentityDisplay

@Composable internal fun EcuIdentificationPanel(state: AppState) {
    HorizontalDivider(Modifier.padding(vertical = 20.dp))
    Text("Centralitas e identificación", style = MaterialTheme.typography.titleLarge)
    if (state.ecuIdentificationBusy) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
        Text("Leyendo referencias del vehículo…", style = MaterialTheme.typography.bodyMedium)
    }
    state.ecuIdentificationError?.let { Text(it, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium) }
    val report = state.ecuIdentification
    if (report == null) {
        Text("Las referencias se consultan automáticamente tras verificar el VIN. Solo aparecen los datos que la ECU entregue.",
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Text("Lectura guardada · ${localDateLabel(report.utc)}", style = MaterialTheme.typography.bodySmall)
    if (report.partial) Text("Identificación parcial: algunas referencias no están disponibles.",
        Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
    if (!state.identityConfirmed) Text("Datos de una conexión anterior a este vehículo.", style = MaterialTheme.typography.bodySmall)
    if (report.fields.isEmpty()) Text("El vehículo no devolvió referencias compatibles en esta lectura.")
    report.fields.groupBy { it.ecu }.forEach { (ecu, fields) ->
        val identity = EcuIdentityDisplay.describe(state.activeVehicle, report, ecu)
        Text(identity.name, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        Text("ECU $ecu · ${identity.evidence}", style = MaterialTheme.typography.bodySmall)
        fields.forEach { field -> InfoLine(field.label, field.value) }
    }
    Disclosure("origen y alcance de la identificación") {
        Text("El VIN identifica el vehículo. Las referencias de hardware, software y calibración se leen por separado; no todos los vehículos las exponen.", style = MaterialTheme.typography.bodySmall)
        report.fields.forEach { field ->
            Text("${field.label}: ${field.source} · ${field.command} · ECU ${field.ecu}", style = MaterialTheme.typography.bodySmall)
        }
        Text("Consultas realizadas: ${report.attemptedCommands.joinToString()}", style = MaterialTheme.typography.bodySmall)
    }
}
