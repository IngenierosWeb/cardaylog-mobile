package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.presentation.*
import com.ingenierosweb.jumper.presentation.molecules.AsyncActionButton

@Composable internal fun ConnectionPanel(state: AppState, vehicleActions: VehicleActions, management: VehicleManagementActions, onConfirm: () -> Unit) {
    val status = state.connectionStatus
    var details by rememberSaveable { mutableStateOf(false) }
    Surface(tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (status.inProgress) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Icon(when (status.phase) {
                    ConnectionPhase.READY -> Icons.Outlined.CheckCircleOutline
                    ConnectionPhase.ERROR -> Icons.Outlined.ErrorOutline
                    else -> Icons.Outlined.Info
                }, contentDescription = null, modifier = Modifier.size(20.dp),
                    tint = if (status.phase == ConnectionPhase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                Text("OBD", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text(status.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                IconButton({ details = !details }, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { stateDescription = if (details) "Expandido" else "Contraído" }) {
                    Icon(if (details) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        if (details) "Ocultar detalles de conexión" else "Ver detalles de conexión")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(state.activeVehicle?.let { "Conexión: ${it.name}" }
                    ?: if (status.inProgress) "Identificando vehículo" else "Sin vehículo conectado", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ConnectionAction(state, vehicleActions, management, onConfirm)
            }
            val retryText = buildList {
                if (status.phase == ConnectionPhase.RECONNECTING && status.attempt > 0) add("Intento ${status.attempt}")
                status.retryInSeconds?.let {
                    add(if (status.phase == ConnectionPhase.RECONNECTING) "próximo intento en ${it.coerceAtLeast(0)} s"
                        else "Nueva comprobación en ${it.coerceAtLeast(0)} s")
                }
            }.joinToString(" · ")
            if (retryText.isNotEmpty()) Text(retryText, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
            if (status.phase == ConnectionPhase.VIN_UNAVAILABLE) {
                Text("ECU responde · identificación pendiente", style = MaterialTheme.typography.bodySmall)
            }
            if (status.phase == ConnectionPhase.AWAITING_VEHICLE &&
                state.identification?.vins?.singleOrNull()?.let(com.ingenierosweb.jumper.domain.VinIdentity::normalize) != null) {
                Button(onConfirm, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Confirmar vehículo") }
            }
            if (details) {
                val explanation = when (status.phase) {
                    ConnectionPhase.WAITING_ENGINE, ConnectionPhase.WAITING_VIN ->
                        "La espera de datos es normal si el vehículo está en reposo; no indica una avería. La comprobación continuará automáticamente."
                    ConnectionPhase.VIN_UNAVAILABLE -> "Hay comunicación con la ECU, pero todavía no ha devuelto un VIN válido. La búsqueda continuará automáticamente."
                    ConnectionPhase.ENGINE_REJECTED -> "La ECU responde, pero no permite leer datos en esta sesión. Esto no confirma una avería."
                    ConnectionPhase.WAITING_START -> if (status.retryInSeconds != null)
                        "El adaptador puede descansar. Se comprobará de nuevo automáticamente; Cancelar pausa la observación." else null
                    ConnectionPhase.READING_FAULTS -> "Cancelar detiene la lectura y desconecta el adaptador."
                    else -> null
                }
                explanation?.let { Text(it, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall) }
                status.detail?.takeIf { it.isNotBlank() }?.let {
                    Text(it, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable private fun ConnectionAction(state: AppState, vehicleActions: VehicleActions, management: VehicleManagementActions, onConfirm: () -> Unit) {
    val status = state.connectionStatus
    val scheduledWait = status.phase == ConnectionPhase.WAITING_START && status.retryInSeconds != null
    if (status.canDisconnect || state.vehicleSessionActive || scheduledWait) {
        OutlinedButton(management.disconnect, Modifier.heightIn(min = 48.dp), enabled = status.phase != ConnectionPhase.DISCONNECTING) {
            Text(when {
                status.phase == ConnectionPhase.DISCONNECTING -> "Cerrando…"
                status.inProgress || scheduledWait -> "Cancelar"
                else -> "Desconectar"
            })
        }
    } else if (state.linkedAddress == null) {
        AsyncActionButton("Vincular", "Vinculando…", AppOperation.PAIR in state.operations,
            vehicleActions.pair, enabled = !state.recording)
    } else if (state.activeVehicle == null) {
        TextButton(onConfirm, Modifier.heightIn(min = 48.dp)) { Text("Elegir vehículo") }
    } else if (status.canConnect) {
        AsyncActionButton("Conectar", "Conectando…", status.inProgress,
            vehicleActions.connect)
    } else if (status.phase == ConnectionPhase.WAITING_PERMISSION) {
        TextButton(vehicleActions.connect, Modifier.heightIn(min = 48.dp)) { Text("Revisar permisos") }
    }
}
