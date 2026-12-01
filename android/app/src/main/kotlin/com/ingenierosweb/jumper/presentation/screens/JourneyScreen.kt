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
import com.ingenierosweb.jumper.presentation.organisms.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.ingenierosweb.jumper.presentation.JourneyActions
import com.ingenierosweb.jumper.presentation.RefuelingActions
import com.ingenierosweb.jumper.presentation.HeaterActions

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun JourneyScreen(state: AppState, actions: JourneyActions, refueling: RefuelingActions, heater: HeaterActions,
    onRefuelHistory: () -> Unit = {}) {
    Text(state.activeVehicle?.let { "Viaje de ${it.name}" } ?: "Sin vehículo seleccionado",
        style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 12.dp))
    val tripBusy = state.operations.any { it == AppOperation.START_TRIP || it == AppOperation.STOP_TRIP }
    if (!state.recording) {
        JourneyReadiness(state)
        Spacer(Modifier.height(12.dp))
    }
    AsyncActionButton(if (state.recording) "Finalizar y guardar" else "Iniciar viaje",
        if (state.recording) "Guardando viaje…" else "Iniciando viaje…", tripBusy,
        if (state.recording) actions.stop else actions.start, Modifier.fillMaxWidth(),
        enabled = state.recording || (state.identityConfirmed && state.connectionStatus.isReady))
    Spacer(Modifier.height(12.dp))
    var mode by rememberSaveable { mutableIntStateOf(0) }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Conducción", "Explorar", "Consumos").forEachIndexed { index, label ->
            FilterChip(selected = mode == index, onClick = { mode = index }, label = { Text(label) },
                modifier = Modifier.heightIn(min = 48.dp))
        }
    }
    Spacer(Modifier.height(12.dp))
    if (mode == 2) {
        OutlinedButton(onClick = onRefuelHistory, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Ver historial completo de repostajes") }
        FuelScreen(state, actions, refueling, heater)
        return
    }
    if (!state.recording && mode == 0) {
        Text("El panel de conducción aparecerá al iniciar un viaje.", style = MaterialTheme.typography.bodyMedium)
    } else if (mode == 1) {
        RouteChart(state.route)
        Spacer(Modifier.height(20.dp))
        TripExplorer(state.tripSeries, state.sessionId ?: "live", state.terrain.altitudeReference)
        Spacer(Modifier.height(20.dp))
        TerrainReadouts(state.terrain)
        Spacer(Modifier.height(20.dp))
        SignalReadings(state)
    } else DrivingReadouts(state, actions.resetConsumptionSegment)
    Spacer(Modifier.height(20.dp))
    Text("El registro continúa con la pantalla apagada y al usar otras apps.", Modifier.padding(top = 10.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
