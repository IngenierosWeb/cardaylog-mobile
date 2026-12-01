package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.AppOperation
import com.ingenierosweb.jumper.presentation.molecules.AsyncActionButton
import com.ingenierosweb.jumper.presentation.molecules.Disclosure
import com.ingenierosweb.jumper.presentation.molecules.GarageVehicleRow
import com.ingenierosweb.jumper.domain.*
import com.ingenierosweb.jumper.presentation.VehicleManagementActions
import com.ingenierosweb.jumper.presentation.molecules.InfoLine

@Composable internal fun VehicleManagementPanel(
    state: AppState,
    actions: VehicleManagementActions,
    showGarage: Boolean = true,
    connectedVehicle: Vehicle? = null,
    onOpenVehicle: (String) -> Unit = actions.select,
    onBackToGarage: () -> Unit = {},
    onConnect: () -> Unit = {},
) {
    var editing by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<Vehicle?>(null) }
    var confirming by remember { mutableStateOf(false) }
    val active = state.activeVehicle
    val vehicleBusy = state.operations.any { it in setOf(AppOperation.VEHICLE_SAVE, AppOperation.VEHICLE_SWITCH, AppOperation.VEHICLE_CONFIRM, AppOperation.VIN_LOOKUP) }
    var submitted by remember { mutableStateOf(false) }
    var previousVehicles by remember { mutableStateOf(state.vehicles) }
    LaunchedEffect(state.vehicles, state.identification) {
        if (submitted && (previousVehicles != state.vehicles || (confirming && state.identification == null))) {
            editing = false
            submitted = false
        }
    }
    if (showGarage) {
        Text("Mis vehículos", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(16.dp))
        AsyncActionButton("Conectar otro vehículo", "Identificando vehículo…", AppOperation.VEHICLE_DISCOVERY in state.operations,
            actions.inspectOther, Modifier.fillMaxWidth().heightIn(min = 48.dp),
            enabled = state.linkedAddress != null && !vehicleBusy && !state.faultsBusy && state.identification == null)
        if (state.recording) Text("Al conectar otro vehículo se guardará y cerrará primero el viaje actual.", style = MaterialTheme.typography.bodySmall)
        if (state.linkedAddress == null) Text("Vincula el adaptador desde el control de conexión para identificar un vehículo.",
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        if (state.vehicles.isEmpty()) {
            Text("Tu garaje está vacío", style = MaterialTheme.typography.titleLarge)
            Text("Conecta un vehículo para identificarlo o añade su ficha. Sus viajes y ajustes se guardarán por separado.",
                Modifier.padding(top = 8.dp))
        }
        for ((owned, label) in listOf(true to "Propios", false to "Visitas")) {
            val vehicles = state.vehicles.filter { it.owned == owned }
            if (vehicles.isNotEmpty()) {
                Text(label, Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                vehicles.forEach { vehicle ->
                    GarageVehicleRow(vehicle, connectedVehicle?.id == vehicle.id, !vehicleBusy) { onOpenVehicle(vehicle.id) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
        OutlinedButton(onClick = { target = null; confirming = false; editing = true },
            modifier = Modifier.padding(top = 16.dp).heightIn(min = 48.dp), enabled = !vehicleBusy) { Text("Añadir vehículo") }
    } else if (active != null) {
        TextButton(onClick = onBackToGarage, modifier = Modifier.heightIn(min = 48.dp)) { Text("Volver al garaje") }
        Text(active.name, style = MaterialTheme.typography.headlineMedium)
        Text(listOf(active.make, active.model, active.year).filter(String::isNotBlank).joinToString(" · ")
            .ifBlank { "Completa la ficha de este vehículo" }, Modifier.padding(top = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (active.owned) "Vehículo propio" else "Vehículo de visita", Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.labelLarge)
        Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onConnect, enabled = !vehicleBusy && !state.recording && state.identification == null &&
                connectedVehicle == null, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (connectedVehicle?.id == active.id) "Conexión actual" else "Conectar este vehículo")
            }
            TextButton(onClick = { target = active; confirming = false; editing = true }, enabled = !vehicleBusy,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Editar") }
        }
        if (connectedVehicle != null && connectedVehicle.id != active.id) Text(
            "Conexión actual: ${connectedVehicle.name}. Puedes consultar esta ficha; desconecta antes de conectar otro vehículo.", style = MaterialTheme.typography.bodySmall)
        InfoLine("VIN", active.vin ?: "Pendiente de identificar al conectar")
        Disclosure("Conexión y detalles técnicos") {
            InfoLine("Perfil", when (active.profile) {
                VehicleProfile.JUMPER_DCU102 -> "Jumper DCU102 · K-Line"
                VehicleProfile.FORD_FIESTA_2002 -> "Ford Fiesta 2002–2008 · CAN"
                VehicleProfile.STANDARD -> "Detección multimarca"
            })
            InfoLine("Configuración", active.protocol.label)
            InfoLine("Protocolo en esta conexión", state.detectedProtocol?.label ?: "Sin verificar")
            state.protocolDetectionSource?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            state.lastConnectionUtc?.let { utc ->
                InfoLine("Última conexión verificada", state.lastConnectionProtocol?.label.orEmpty())
                InfoLine("Lectura", "$utc · ${state.lastConnectionDialect.orEmpty()}")
            }
            InfoLine("Identidad en esta conexión", if (state.identityConfirmed) "VIN verificado" else "Sin verificar")
            if (active.vin != null) {
                Text("Consulta opcional a NHTSA (vPIC). Envía el VIN y requiere internet; puede devolver datos incompletos.", style = MaterialTheme.typography.bodySmall)
                AsyncActionButton("Consultar marca/modelo por VIN", "Consultando VIN…", AppOperation.VIN_LOOKUP in state.operations,
                    actions.lookupVin, enabled = !vehicleBusy && state.identification == null)
            }
        }
    }
    state.identification?.let { identity ->
        ElevatedCard(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val receivedVin = identity.vins.singleOrNull()?.let(VinIdentity::normalize)
                Text(if (receivedVin == null) "Identificación pendiente" else "Vehículo identificado", style = MaterialTheme.typography.titleMedium)
                Text(identity.message)
                Text(if (receivedVin == null) "Se necesita un único VIN válido para guardar los datos en su ficha." else "VIN recibido: $receivedVin")
                Text("La nueva conexión mantiene sus datos separados hasta confirmar el vehículo.", style = MaterialTheme.typography.bodySmall)
                state.vehicles.filter { vehicle -> receivedVin != null && (vehicle.vin == receivedVin || (vehicle.vin == null && actions.canAssociate(vehicle.id))) }.forEach { vehicle ->
                    AsyncActionButton("Confirmar: ${vehicle.name}", "Confirmando vehículo…", AppOperation.VEHICLE_CONFIRM in state.operations,
                        { actions.confirm(identity.token, vehicle.id, null) }, Modifier.fillMaxWidth(), enabled = !vehicleBusy)
                }
                if (receivedVin != null) Button(onClick = { target = null; confirming = true; editing = true }, enabled = !vehicleBusy) { Text("Crear vehículo de visita") }
                else Text(if (identity.vins.size > 1) "Las centralitas devuelven VIN contradictorios. Los datos siguen sin asignar."
                    else "No se puede omitir la lectura del VIN. Puedes esperar o cancelar sin modificar tus vehículos.")
            }
        }
    }
    if (editing) VehicleEditor(target, busy = vehicleBusy, technicalLocked = target != null && target?.id == connectedVehicle?.id,
        onDismiss = { if (!vehicleBusy) editing = false }) { draft ->
        previousVehicles = state.vehicles
        submitted = true
        if (confirming) state.identification?.let { actions.confirm(it.token, null, draft) }
        else actions.save(draft, target?.id)
    }
}
