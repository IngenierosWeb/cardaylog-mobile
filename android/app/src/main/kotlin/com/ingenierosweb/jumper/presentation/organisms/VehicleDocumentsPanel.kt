package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.VehicleHistoryEntry
import java.text.NumberFormat
import java.util.Locale
import com.ingenierosweb.jumper.application.VehicleDocumentCategory
import com.ingenierosweb.jumper.application.VehicleDocumentDetails
import com.ingenierosweb.jumper.application.isVehicleDocumentDate

internal data class VehicleDocumentRow(
    val key: String,
    val title: String,
    val filename: String,
    val info: String,
    val status: String,
    val canOpen: Boolean = false,
    val canDownload: Boolean = false,
)

internal data class VehicleHistoryRow(val entry: VehicleHistoryEntry, val attachments: List<Pair<String, String>>)

internal data class VehicleDocumentsUi(
    val local: List<VehicleDocumentRow>?,
    val archived: List<VehicleDocumentRow>,
    val serverChecked: Boolean,
    val pendingDownloads: Int,
    val pendingNames: List<String>,
    val busy: String?,
    val progress: Float?,
    val feedback: String?,
    val localError: String?,
    val history: List<VehicleHistoryRow> = emptyList(),
    val historyError: String? = null,
)

internal data class VehicleDocumentsActions(
    val pick: () -> Unit,
    val save: (List<VehicleDocumentDetails>) -> Unit,
    val dismissPicker: () -> Unit,
    val listServer: () -> Unit,
    val download: (String) -> Unit,
    val downloadAll: () -> Unit,
    val open: (String, Boolean) -> Unit,
    val cancel: () -> Unit,
)

@Composable internal fun VehicleDocumentsPanel(state: VehicleDocumentsUi, actions: VehicleDocumentsActions) {
    val enabled = state.busy == null
    ElevatedCard(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Documentos del vehículo", style = MaterialTheme.typography.titleLarge)
            Button(onClick = actions.pick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Añadir documentos")
            }
            state.busy?.let {
                val progress = state.progress
                if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                TextButton(onClick = actions.cancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancelar") }
            }
            state.feedback?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium) }

            state.localError?.let { Text(it) }
            if (!state.local.isNullOrEmpty()) {
                Text("Guardados desde este móvil", style = MaterialTheme.typography.titleMedium)
                DocumentRows(state.local, enabled, actions)
            }

            HorizontalDivider()
            Text("Expediente del vehículo", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = actions.listServer, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if (state.serverChecked) "Actualizar lista del servidor" else "Consultar servidor")
            }
            if (state.pendingDownloads > 0) Button(onClick = actions.downloadAll, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Descargar expediente (${state.pendingDownloads})")
            }
            val (originals, structured) = state.archived.partition { it.filename.substringAfterLast('.', "").lowercase(Locale.ROOT) !in setOf("json", "csv", "log", "py", "sh", "bat", "bin", "zip") }
            if (originals.isNotEmpty()) DocumentRows(originals, enabled, actions)
            var showStructured by remember { mutableStateOf(false) }
            if (structured.isNotEmpty()) {
                TextButton(onClick = { showStructured = !showStructured }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (showStructured) "Ocultar datos del expediente" else "Datos del expediente (${structured.size})")
                }
                if (showStructured) DocumentRows(structured, enabled, actions)
            }
            if (state.archived.isEmpty() && state.local.isNullOrEmpty() && state.busy == null) {
                Text(if (state.serverChecked) "No se encontraron documentos para este vehículo en el expediente consultado."
                    else "No hay copias disponibles en este móvil. Consulta el expediente cuando tengas conexión.")
            }
        }
    }
    if (state.pendingNames.isNotEmpty() && enabled) {
        key(state.pendingNames) { VehicleDocumentImportDialog(state.pendingNames, actions.dismissPicker, actions.save) }
    }
}

@Composable private fun DocumentRows(rows: List<VehicleDocumentRow>, enabled: Boolean, actions: VehicleDocumentsActions) {
    var visible by remember { mutableIntStateOf(12) }
    rows.take(visible).forEach { row ->
        key(row.key) {
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (row.filename != row.title) Text(row.filename, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(row.info, style = MaterialTheme.typography.bodySmall)
                Text(row.status, style = MaterialTheme.typography.bodySmall)
                if (row.canOpen) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { actions.open(row.key, false) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Abrir") }
                    TextButton(onClick = { actions.open(row.key, true) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Compartir") }
                }
                if (row.canDownload) TextButton(onClick = { actions.download(row.key) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Descargar")
                }
            }
        }
    }
    if (visible < rows.size) TextButton(onClick = { visible += 12 }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Text("Ver más documentos (${rows.size - visible})")
    }
}

@Composable private fun VehicleDocumentImportDialog(
    names: List<String>, onDismiss: () -> Unit, onImport: (List<VehicleDocumentDetails>) -> Unit,
) {
    val details = remember { mutableStateListOf<VehicleDocumentDetails>().apply { addAll(names.map { VehicleDocumentDetails() }) } }
    var index by remember { mutableIntStateOf(0) }
    var choosingCategory by remember { mutableStateOf(false) }
    val current = details[index]
    val validDate = current.date.isEmpty() || isVehicleDocumentDate(current.date)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (names.size == 1) "Añadir documento" else "Documento ${index + 1} de ${names.size}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(names[index], style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(current.title, { details[index] = current.copy(title = it.take(160)) },
                    label = { Text("Título (opcional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(current.date, { details[index] = current.copy(date = it.take(10)) },
                    label = { Text("Fecha (AAAA-MM-DD)") }, isError = !validDate, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Column {
                    OutlinedButton(onClick = { choosingCategory = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(current.category.label) }
                    DropdownMenu(expanded = choosingCategory, onDismissRequest = { choosingCategory = false }) {
                        VehicleDocumentCategory.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                details[index] = current.copy(category = option)
                                choosingCategory = false
                            })
                        }
                    }
                }
                if (names.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { index-- }, enabled = index > 0, modifier = Modifier.heightIn(min = 48.dp)) { Text("Anterior") }
                    TextButton(onClick = { index++ }, enabled = index < names.lastIndex, modifier = Modifier.heightIn(min = 48.dp)) { Text("Siguiente") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onImport(details.toList()) }, enabled = details.all { it.date.isEmpty() || isVehicleDocumentDate(it.date) }) {
                Text(if (names.size == 1) "Guardar" else "Guardar ${names.size}")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
