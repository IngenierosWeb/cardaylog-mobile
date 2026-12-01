package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.CloudArchiveState
import java.text.DateFormat
import java.util.Date

@Composable internal fun CloudArchivePanel(
    state: CloudArchiveState,
    onConfigure: (String, String, Boolean) -> Unit,
    onSendNow: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    fun size(bytes: Long) = android.text.format.Formatter.formatFileSize(context, bytes)
    var endpoint by remember(state.endpoint) { mutableStateOf(state.endpoint.ifBlank { "https://furgo.ingenierosweb.co" }) }
    var token by remember { mutableStateOf("") }
    var enabled by remember(state.enabled) { mutableStateOf(state.enabled) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Archivo privado", style = MaterialTheme.typography.titleLarge)
        Text("Envía los registros actuales e históricos del teléfono a tu servidor. Incluye ubicaciones. Conserva los originales en el móvil. Al cambiar la URL, introduce también su token.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(value = endpoint, onValueChange = { endpoint = it }, label = { Text("Dirección del servidor") },
            placeholder = { Text("https://furgo.ingenierosweb.co") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !state.running)
        OutlinedTextField(value = token, onValueChange = { token = it }, label = { Text(if (state.tokenPresent) "Nueva clave de acceso (vacío conserva la guardada)" else "Clave de acceso") },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !state.running)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Envío automático", Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, enabled = !state.running)
        }
        OutlinedButton(onClick = { onConfigure(endpoint, token, enabled); token = "" }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !state.running) {
            Text("Guardar configuración")
        }
        Text(state.detail, style = MaterialTheme.typography.bodyMedium)
        state.knownProgress?.let { progress ->
            Text("Confirmados ${size(progress.confirmedBytes)} de ${size(progress.totalBytes)} · Pendientes ${size(progress.totalBytes - progress.confirmedBytes)}",
                style = MaterialTheme.typography.bodySmall)
            state.inventoryCheckedMs?.let { timestamp ->
                Text("${if (state.inventoryScanComplete) "Inventario revisado" else "Inventario parcial"} · ${progress.confirmedFiles} de ${progress.totalFiles} archivos confirmados · ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(timestamp))}",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (state.running) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("${state.filesPending} archivos pendientes · ${size(state.bytesSent)} confirmados en este lote", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Pausar envío") }
            Text("Los pendientes se conservan. Tras pausarlo, pulsa Enviar pendiente ahora para reanudar.", style = MaterialTheme.typography.bodySmall)
        } else {
            Button(onClick = onSendNow, enabled = state.enabled && state.tokenPresent, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Enviar pendiente ahora") }
        }
        state.lastSuccessMs?.let { timestamp -> Text("Última revisión completa: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timestamp))}", style = MaterialTheme.typography.bodySmall) }
    }
}
