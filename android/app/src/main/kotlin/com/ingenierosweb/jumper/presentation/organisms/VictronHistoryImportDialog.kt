package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ingenierosweb.jumper.application.VictronHistoryImportPhase
import com.ingenierosweb.jumper.application.VictronHistoryImportState
import com.ingenierosweb.jumper.application.VictronHistoryPreview
import java.text.NumberFormat

@Composable fun VictronHistoryImportDialog(
    state: VictronHistoryImportState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onChooseAgain: () -> Unit,
) {
    val saving = state.phase == VictronHistoryImportPhase.SAVING
    val reading = state.phase == VictronHistoryImportPhase.READING
    val done = state.phase == VictronHistoryImportPhase.DONE
    var confirmationRequested by remember(state.phase, state.preview) { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (!saving) onDismiss() }, properties = DialogProperties(
        usePlatformDefaultWidth = false, dismissOnBackPress = !saving, dismissOnClickOutside = !saving,
    )) {
        Surface(Modifier.padding(16.dp).widthIn(max = 640.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.heightIn(max = 700.dp).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (done) "CSV conservado" else "Importar histórico Victron",
                    style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.target?.let { target ->
                        Text("Vehículo: ${target.vehicleName}")
                        Text("Equipo de origen: ${target.kind.label} · ${target.equipmentName}")
                        Text("Asociación indicada por ti; no verificada mediante Bluetooth.", style = MaterialTheme.typography.bodySmall)
                    }
                    if (reading || saving) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            Text(if (saving) "Conservando el archivo…" else "Leyendo y comprobando el CSV…", Modifier.weight(1f))
                        }
                    }
                    if (state.phase == VictronHistoryImportPhase.SELECTING) {
                        Text("Elige el CSV exportado desde VictronConnect en el selector de archivos.")
                    }
                    state.message?.takeIf { it.isNotBlank() }?.let { message ->
                        Text(message, color = if (state.phase == VictronHistoryImportPhase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    }
                    state.preview?.let { preview ->
                        Text("Archivo: ${preview.fileName}", style = MaterialTheme.typography.titleSmall)
                        Text("${NumberFormat.getIntegerInstance().format(preview.byteCount)} bytes · ${preview.rowCount} filas")
                        Text("Codificación: ${preview.charset} · Separador: ${delimiterLabel(preview.delimiter)}", style = MaterialTheme.typography.bodySmall)
                        if (!done) HistoryPreviewTable(preview)
                    }
                    if (!done) {
                        Text("Se conservan el CSV original y todas sus celdas. Las fechas y horas quedan tal como aparecen en el archivo; no se deduce su zona horaria ni se convierten a UTC.",
                            style = MaterialTheme.typography.bodySmall)
                        Text("La hora de importación no es la hora de las medidas. El archivo puede contener solo una parte del histórico.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (state.phase == VictronHistoryImportPhase.READY) {
                        Button(onClick = {
                            if (!confirmationRequested) {
                                confirmationRequested = true
                                onConfirm()
                            }
                        }, enabled = state.target != null && state.preview != null && !confirmationRequested,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Confirmar importación") }
                    }
                    if (!reading && !saving && !done) {
                        OutlinedButton(onClick = onChooseAgain, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(if (state.phase == VictronHistoryImportPhase.SELECTING) "Elegir CSV" else "Elegir otro CSV")
                        }
                    }
                    TextButton(onClick = onDismiss, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(if (done) "Cerrar" else if (saving) "Guardando…" else "Cancelar")
                    }
                }
            }
        }
    }
}

@Composable private fun HistoryPreviewTable(preview: VictronHistoryPreview) {
    val rows = preview.sampleRows.take(5)
    Text("Vista previa · ${rows.size} primeras filas", style = MaterialTheme.typography.titleSmall)
    Text("Desliza horizontalmente para ver todas las columnas.", style = MaterialTheme.typography.bodySmall)
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp)) {
            rows.forEachIndexed { index, cells ->
                if (index > 0) HorizontalDivider()
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Fila ${index + 1}", Modifier.width(56.dp), style = MaterialTheme.typography.labelSmall)
                    cells.forEach { cell ->
                        Text(if (cell.isEmpty()) "(vacía)" else cell, Modifier.width(160.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

private fun delimiterLabel(value: String): String = when (value) {
    "," -> "coma (,)"
    ";" -> "punto y coma (;)"
    "\t" -> "tabulador"
    else -> value
}
