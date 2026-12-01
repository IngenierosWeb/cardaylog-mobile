package com.ingenierosweb.jumper.presentation.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.VehicleHistorySection
import com.ingenierosweb.jumper.application.AppOperation
import com.ingenierosweb.jumper.domain.Vehicle
import com.ingenierosweb.jumper.domain.EquipmentPresence
import com.ingenierosweb.jumper.presentation.VehicleManagementActions
import com.ingenierosweb.jumper.presentation.HeaterActions
import com.ingenierosweb.jumper.presentation.molecules.InfoLine
import com.ingenierosweb.jumper.presentation.organisms.VehicleManagementPanel
import com.ingenierosweb.jumper.presentation.organisms.EcuIdentificationPanel
import com.ingenierosweb.jumper.presentation.organisms.HeaterLogPanel
import com.ingenierosweb.jumper.presentation.organisms.LiveDiagnostics
import com.ingenierosweb.jumper.presentation.organisms.LiveEcuPanel

@Composable internal fun VehicleScreen(
    state: AppState,
    management: VehicleManagementActions,
    documents: @Composable (Vehicle) -> Unit = {},
    connectedVehicle: Vehicle? = state.activeVehicle.takeIf { state.vehicleSessionActive },
    onHistory: (VehicleHistorySection) -> Unit = {},
    onConnect: () -> Unit = {},
    onDiagnostics: () -> Unit = {},
    heaterActions: HeaterActions = HeaterActions({ _, _ -> }, {}),
    energy: @Composable () -> Unit = {},
) {
    var showGarage by rememberSaveable { mutableStateOf(true) }
    var section by rememberSaveable(state.activeVehicle?.id) { mutableIntStateOf(0) }
    val vehicle = state.activeVehicle
    val garageVisible = showGarage || vehicle == null || state.identification != null
    val top = remember { BringIntoViewRequester() }
    LaunchedEffect(garageVisible, vehicle?.id) { top.bringIntoView() }
    Spacer(Modifier.height(1.dp).bringIntoViewRequester(top))
    BackHandler(enabled = !garageVisible) { showGarage = true }
    VehicleManagementPanel(state, management, garageVisible, connectedVehicle,
        onOpenVehicle = { id ->
            if (vehicle?.id != id) management.select(id)
            section = 0
            showGarage = false
        }, onBackToGarage = { showGarage = true }, onConnect = onConnect)
    if (garageVisible || vehicle == null) return
    if (AppOperation.VEHICLE_SWITCH in state.operations) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 16.dp))
        Text("Cargando la ficha y su histórico…", style = MaterialTheme.typography.bodyMedium)
        return
    }
    state.message?.let { Text(it, Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
    HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 12.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = section == 4, onClick = { section = 4 },
            label = { Text("Datos en vivo") }, modifier = Modifier.weight(1f).heightIn(min = 48.dp))
        FilterChip(selected = section == 5, onClick = { section = 5 },
            label = { Text("Centralitas") }, modifier = Modifier.weight(1f).heightIn(min = 48.dp))
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(0 to "Resumen", 1 to "Historial", 3 to "Equipamiento").forEach { (index, label) ->
            FilterChip(selected = section == index, onClick = { section = index }, label = { Text(label) })
        }
    }
    Spacer(Modifier.height(16.dp))
    Button(onClick = onDiagnostics, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text("Diagnóstico de este vehículo")
    }
    Spacer(Modifier.height(16.dp))
    when (section) {
        0 -> {
            Text("Datos de ${vehicle.name}", style = MaterialTheme.typography.titleLarge)
            Text("La ficha y los registros pertenecen únicamente a este vehículo.",
                Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            InfoLine("Viajes guardados", state.history.count { !it.demo }.toString())
            Button(onClick = { onHistory(VehicleHistorySection.TRIPS) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Historial del vehículo") }
            InfoLine("Calefacción", equipmentLabel(vehicle.heaterPresence))
            InfoLine("Victron", equipmentLabel(vehicle.victronPresence))
            EcuIdentificationPanel(state)
        }
        1 -> {
            Text("Historial de ${vehicle.name}", style = MaterialTheme.typography.titleLarge)
            VehicleHistorySection.entries.forEach { target ->
                OutlinedButton(onClick = { onHistory(target) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(target.label) }
            }
        }
        2 -> OutlinedButton(onClick = { onHistory(VehicleHistorySection.DOCUMENTS) }) { Text("Abrir documentos del vehículo") }
        4 -> LiveDiagnostics(state, onConnect)
        5 -> {
            LiveEcuPanel(state, onConnect)
            EcuIdentificationPanel(state)
        }
        else -> {
            Text("Equipamiento de ${vehicle.name}", style = MaterialTheme.typography.titleLarge)
            Text("Configúralo desde Editar. Los equipos y sus ajustes no se comparten entre vehículos.",
                Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            InfoLine("Calefacción de gasoil", equipmentLabel(vehicle.heaterPresence))
            if (vehicle.heaterPresent) {
                Text("Registra el uso de la calefacción de este vehículo. La presencia del equipo no implica lectura o control por OBD.",
                    Modifier.padding(top = 8.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
                key(vehicle.id) { HeaterLogPanel(state, heaterActions) }
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
            }
            InfoLine("Victron", equipmentLabel(vehicle.victronPresence))
            if (vehicle.victronPresence != EquipmentPresence.ABSENT) energy()
            else Text("Este vehículo está configurado sin equipos Victron.", Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun equipmentLabel(presence: EquipmentPresence): String = when (presence) {
    EquipmentPresence.UNKNOWN -> "Sin confirmar"
    EquipmentPresence.ABSENT -> "No tiene"
    EquipmentPresence.PRESENT -> "Tiene"
}
