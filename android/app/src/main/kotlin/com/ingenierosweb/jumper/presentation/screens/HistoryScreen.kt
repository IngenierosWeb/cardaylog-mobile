package com.ingenierosweb.jumper.presentation.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.AppOperation
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import com.ingenierosweb.jumper.presentation.HistoryActions

@Composable internal fun HistoryScreen(state: AppState, actions: HistoryActions, showTitle: Boolean = true) {
    if (showTitle) Text("Histórico de ${state.activeVehicle?.name ?: "vehículo sin identificar"}",
        style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 12.dp))
    if (state.tripLoading || AppOperation.TRIP_LOAD in state.operations) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Abriendo viaje…", Modifier.padding(vertical = 16.dp))
        TextButton(actions.closeTrip, Modifier.heightIn(min = 48.dp)) { Text("Cancelar y volver al historial") }
        return
    }
    val trip = state.selectedTrip
    if (trip != null) {
        TripDetailsScreen(trip, actions, AppOperation.EXPORT in state.operations)
        return
    }
    LaunchedEffect(state.activeVehicle?.id, state.history) {
        if (state.activeVehicle != null && !state.routeHistoryLoading) actions.loadMap()
    }
    Text("Guardados en tu móvil", style = MaterialTheme.typography.titleLarge)
    Text("Abre un viaje para revisar el recorrido y comparar las señales.", Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(18.dp))
    val history = state.history.filterNot { it.demo }
    if (history.isEmpty()) {
        Icon(Icons.Outlined.Route, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
        Text("Tu primer viaje empieza aquí.", Modifier.padding(top = 18.dp), style = MaterialTheme.typography.headlineMedium)
        Text("Conecta tu vehículo para registrar un viaje. Tus recorridos se guardarán aquí.", Modifier.padding(top = 10.dp))
    }
    if (state.activeVehicle != null && history.isNotEmpty()) {
        var expanded by remember(state.activeVehicle?.id) { mutableStateOf(false) }
        TextButton(onClick = { expanded = !expanded }, Modifier.heightIn(min = 48.dp)) {
            Text(if (expanded) "Ocultar mapa de todos los viajes" else "Ver mapa de todos los viajes")
        }
        if (expanded) {
            Text("Recorridos de este vehículo", style = MaterialTheme.typography.titleMedium)
            if (state.routeHistoryLoading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Cargando posiciones GPS…")
            }
            state.routeHistoryError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val routes = state.routeHistory?.takeIf { it.vehicleId == state.activeVehicle?.id }
            if (routes != null) {
                Text(routes.routes.size.toString() + " viajes con GPS · " + routes.pointCount + " posiciones dibujadas", style = MaterialTheme.typography.bodySmall)
                com.ingenierosweb.jumper.presentation.organisms.RecordedRouteMap(routes.routes.flatMap { it.segments })
            }
            TextButton(onClick = actions.loadMap, enabled = !state.routeHistoryLoading, modifier = Modifier.heightIn(min = 48.dp)) { Text("Actualizar recorridos") }
        }
        Spacer(Modifier.height(12.dp))
    }
    history.forEach { summary ->
        Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Abrir viaje", onClick = { actions.openTrip(summary.id) })
            .heightIn(min = 72.dp).padding(vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(localDateLabel(summary.started), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Icon(Icons.Outlined.ChevronRight, "Abrir viaje")
            }
            Text(listOf(
                summary.distanceKm?.let { "${number(it)} km" } ?: "Distancia no disponible",
                summary.durationSeconds?.let { elapsedLabel(it) } ?: "Duración no disponible"
            ).joinToString(" · "), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyLarge)
            if (summary.complete == false || summary.interrupted) Text(
                if (summary.interrupted) "Registro interrumpido" else if (state.recording && summary.id == state.sessionId) "Grabando ahora" else "Registro sin cerrar",
                Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Disclosure("datos del registro") {
                Text(summary.liters?.let { "Combustible estimado registrado: ${number(it, 2)} l" } ?: "Combustible no disponible",
                    style = MaterialTheme.typography.bodySmall)
                Text("${summary.samples} lecturas · ${number(summary.bytes / 1024.0, 0)} KB", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .16f))
    }
    Spacer(Modifier.height(22.dp))
    AsyncActionButton("Guardar todos los registros", "Preparando exportación…", AppOperation.EXPORT in state.operations, actions.save, Modifier.fillMaxWidth())
}
