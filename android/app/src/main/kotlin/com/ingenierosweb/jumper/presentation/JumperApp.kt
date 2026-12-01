package com.ingenierosweb.jumper.presentation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.VehicleHistorySection
import androidx.activity.compose.BackHandler
import com.ingenierosweb.jumper.presentation.design.JumperTheme
import com.ingenierosweb.jumper.presentation.screens.*
import com.ingenierosweb.jumper.presentation.templates.JumperScaffold

@Composable fun JumperApp(state: AppState, actions: AppActions, backgroundAllowed: Boolean, bluetoothAllowed: Boolean,
    mapTiles: com.ingenierosweb.jumper.application.MapTileSource = com.ingenierosweb.jumper.application.MapTileSource { null },
    energyState: com.ingenierosweb.jumper.application.VictronState? = null,
    archiveState: com.ingenierosweb.jumper.application.CloudArchiveState? = null,
    documents: @Composable (com.ingenierosweb.jumper.domain.Vehicle) -> Unit = {},
    garageState: AppState? = null,
    garageManagement: VehicleManagementActions? = null,
    garageHistory: HistoryActions? = null,
    onGarageConnect: () -> Unit = {},
    garageHeater: HeaterActions = HeaterActions({ _, _ -> }, {}),
    garageDiagnostics: DiagnosticsActions? = null,
    archiveAccount: @Composable () -> Unit = {},
    remoteControl: @Composable () -> Unit = {},
    vehicleHistory: @Composable (com.ingenierosweb.jumper.domain.Vehicle, VehicleHistorySection) -> Unit = { _, _ -> }) {
    CompositionLocalProvider(LocalMapTileSource provides mapTiles) { JumperTheme {
        BackHandler(enabled = state.selectedTrip != null || state.tripLoading || garageState?.selectedTrip != null || garageState?.tripLoading == true) {
            actions.history.closeTrip(); garageHistory?.closeTrip()
        }
        var tab by rememberSaveableInt()
        var browsingHistory by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        var historySection by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(VehicleHistorySection.TRIPS) }
        var browsingDiagnostics by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        val viewed = com.ingenierosweb.jumper.application.GarageViewState.combine(garageState ?: state, state)
        val management = garageManagement ?: actions.management
        val history = garageHistory ?: actions.history
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(state.messageRevision, state.message) {
            state.message?.let { snackbar.showSnackbar(it); actions.diagnostics.dismiss() }
        }
        JumperScaffold(tab, state.selectedTrip?.id,
            state.connection,
            snackbar, connectionPanel = { com.ingenierosweb.jumper.presentation.organisms.ConnectionPanel(state, actions.vehicle, actions.management) { tab = 0 } }, onTabSelected = { index -> if (tab != index) { actions.history.closeTrip(); garageHistory?.closeTrip() }; browsingHistory = index == 2 && garageState != null; browsingDiagnostics = index == 3 && garageState != null; tab = index }) {
            if (tab == 0) { archiveAccount(); Spacer(Modifier.height(12.dp)) }
            key(state.activeVehicle?.id) {
                when (tab) {
                    0 -> VehicleScreen(viewed.copy(identification = state.identification), management, documents = documents,
                        connectedVehicle = state.activeVehicle.takeIf { state.vehicleSessionActive || state.identityConfirmed || state.recording },
                        onHistory = { section -> historySection = section; browsingHistory = true; tab = 2 }, onConnect = onGarageConnect,
                        onDiagnostics = { browsingDiagnostics = true; tab = 3 }, heaterActions = garageHeater) {
                        energyState?.let { energy ->
                            Spacer(Modifier.height(24.dp))
                            com.ingenierosweb.jumper.presentation.organisms.VictronPanel(energy, actions.energy.save,
                                actions.energy.remove, actions.energy.enabled, actions.energy.refresh, actions.energy.importHistory, archiveState)
                        }
                    }
                    1 -> JourneyScreen(state, actions.journey, actions.refueling, actions.heater, onRefuelHistory = {
                        state.activeVehicle?.id?.let { management.select(it) }
                        historySection = VehicleHistorySection.REFUELS; browsingHistory = true; tab = 2
                    })
                    2 -> {
                        Text(viewed.activeVehicle?.name ?: "Selecciona un vehículo en Garaje", Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            VehicleHistorySection.entries.chunked(2).forEach { sections ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    sections.forEach { section ->
                                        FilterChip(selected = historySection == section, onClick = { historySection = section },
                                            label = { Text(section.label) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp))
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        if (historySection == VehicleHistorySection.TRIPS) HistoryScreen(viewed, history, showTitle = false)
                        viewed.activeVehicle?.let { vehicle -> vehicleHistory(vehicle, historySection) }
                    }
                    else -> DiagnosticsScreen(if (browsingDiagnostics) viewed else state,
                        if (browsingDiagnostics) garageDiagnostics ?: actions.diagnostics else actions.diagnostics, actions.vehicle.pair, backgroundAllowed, bluetoothAllowed, actions.management.disconnect) {
                        archiveState?.let { archive ->
                            com.ingenierosweb.jumper.presentation.organisms.CloudArchivePanel(archive,
                                actions.archive.configure, actions.archive.send, actions.archive.cancel)
                        }
                        remoteControl()
                    }
                }
            }
        }
    } }
}
@Composable private fun rememberSaveableInt(): MutableIntState = androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
