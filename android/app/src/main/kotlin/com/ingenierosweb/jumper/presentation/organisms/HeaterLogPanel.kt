package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.AppOperation
import com.ingenierosweb.jumper.domain.HeaterUsageEntry
import com.ingenierosweb.jumper.presentation.HeaterActions

@Composable internal fun HeaterLogPanel(state: AppState, actions: HeaterActions) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var formVersion by rememberSaveable { mutableIntStateOf(0) }
    var deleteEntry by remember { mutableStateOf<HeaterUsageEntry?>(null) }
    var submittedEntries by remember { mutableStateOf<List<HeaterUsageEntry>?>(null) }
    val activeDemo = state.demo && state.recording
    val heaterBusy = state.operations.any { it == AppOperation.HEATER_SAVE || it == AppOperation.HEATER_DELETE }
    val editing = state.heaterEntries.firstOrNull { it.id == editingId }
    LaunchedEffect(state.heaterEntries) {
        if (submittedEntries != null && submittedEntries != state.heaterEntries) {
            editingId = null
            formVersion++
            submittedEntries = null
        }
    }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
        Text("Registro de calefacción", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            contentDescription = if (expanded) "Plegar registro de calefacción" else "Desplegar registro de calefacción")
    }
    Text("${state.heaterSummary.entries} registros · uso, litros y coste por viaje/lugar",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (AppOperation.HEATER_DELETE in state.operations) com.ingenierosweb.jumper.presentation.molecules.AsyncActionButton("Eliminar", "Eliminando calefacción…", true, {}, Modifier.fillMaxWidth())
    if (!expanded) return
    Text("Anota varios días bajo el mismo viaje/lugar, aunque hayas hecho varios trayectos. Los días no se convierten en horas de uso.",
        Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
    Text("El coste de calefacción forma parte del gasoil comprado: no se añade otra vez al total de repostajes.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (activeDemo) Text("No hay una sesión real disponible para modificar estos registros.",
        Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.error)
    state.heaterMessage?.let { Text(it, Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.error) }
    Spacer(Modifier.height(12.dp))
    HeaterUsageReadouts(state.heaterSummary, state.heaterEntries.count { it.hours != null })
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
    key(editingId, formVersion) {
        HeaterUsageForm(state, editing, !activeDemo && !heaterBusy, onSave = { draft ->
            submittedEntries = state.heaterEntries
            actions.save(draft, editingId)
        }, onNew = { editingId = null; formVersion++ })
    }
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
    HeaterUsageHistory(state.heaterEntries, !activeDemo && !heaterBusy,
        onEdit = { editingId = it.id; formVersion++ }, onDelete = { deleteEntry = it })
    deleteEntry?.let { entry ->
        AlertDialog(onDismissRequest = { deleteEntry = null }, title = { Text("¿Eliminar este uso de calefacción?") },
            text = { Text("Se eliminará el registro de ${entry.travel}. Las estimaciones ya guardadas conservarán su referencia original.") },
            confirmButton = { TextButton(onClick = {
                deleteEntry = null
                if (editingId == entry.id) { editingId = null; formVersion++ }
                actions.remove(entry.id)
            }, enabled = !activeDemo && !heaterBusy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Eliminar") } },
            dismissButton = { TextButton(onClick = { deleteEntry = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancelar") } })
    }
}
