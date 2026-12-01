package com.ingenierosweb.jumper.presentation.organisms

import com.ingenierosweb.jumper.presentation.molecules.RadioChoiceGroup

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.domain.*
import com.ingenierosweb.jumper.presentation.molecules.AsyncActionButton
import com.ingenierosweb.jumper.presentation.molecules.AutocompleteField

@Composable internal fun VehicleEditor(vehicle: Vehicle?, busy: Boolean, technicalLocked: Boolean = false, onDismiss: () -> Unit, onSave: (VehicleDraft) -> Unit) {
    var name by remember(vehicle?.id) { mutableStateOf(vehicle?.name ?: "") }
    var make by remember(vehicle?.id) { mutableStateOf(vehicle?.make ?: "") }
    var model by remember(vehicle?.id) { mutableStateOf(vehicle?.model ?: "") }
    var year by remember(vehicle?.id) { mutableStateOf(vehicle?.year ?: "") }
    var owned by remember(vehicle?.id) { mutableStateOf(vehicle?.owned ?: false) }
    var profile by remember(vehicle?.id) { mutableStateOf(vehicle?.profile ?: VehicleProfile.STANDARD) }
    var protocol by remember(vehicle?.id) { mutableStateOf(vehicle?.protocol ?: ObdProtocol.AUTO) }
    var heater by remember(vehicle?.id) { mutableStateOf(vehicle?.heaterPresence ?: EquipmentPresence.UNKNOWN) }
    var victron by remember(vehicle?.id) { mutableStateOf(vehicle?.victronPresence ?: EquipmentPresence.UNKNOWN) }
    var fuelSupply by remember(vehicle?.id) { mutableStateOf(vehicle?.heaterFuelSupply ?: HeaterFuelSupply.UNKNOWN) }
    var technicalExpanded by remember(vehicle?.id) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (vehicle == null) "Nuevo vehículo" else "Editar vehículo") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (technicalLocked) Text("Desconecta para cambiar el perfil o el protocolo. La ficha descriptiva se puede guardar ahora.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(name, { name = it }, enabled = !busy, label = { Text("Nombre") }, singleLine = true)
            Text("Sugerencias locales de vehículos. Puedes escribir otra marca o modelo; no indican compatibilidad electrónica.", style = MaterialTheme.typography.bodySmall)
            AutocompleteField("Marca", make, VehicleCatalog.makes(make), { make = it }, enabled = !busy)
            AutocompleteField("Modelo", model, VehicleCatalog.models(make, model), { model = it }, enabled = !busy)
            AutocompleteField("Año", year, VehicleCatalog.years(year, java.time.Year.now().value), { year = it },
                enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            ToggleLine("Vehículo propio (desactivado: visita)", owned, !busy) { owned = it }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("Equipamiento de este vehículo", style = MaterialTheme.typography.titleSmall)
            Text("Indica lo que lleva. Estos ajustes no se comparten con otros vehículos.", style = MaterialTheme.typography.bodySmall)
            RadioChoiceGroup("Calefacción de gasoil", EquipmentPresence.entries, heater, !busy, ::equipmentLabel) { heater = it }
            if (heater == EquipmentPresence.PRESENT) {
                RadioChoiceGroup("Origen del gasoil", HeaterFuelSupply.entries, fuelSupply, !busy, { option ->
                    when (option) {
                        HeaterFuelSupply.UNKNOWN -> "Sin confirmar"
                        HeaterFuelSupply.MAIN_TANK -> "Depósito principal"
                        HeaterFuelSupply.SEPARATE_TANK -> "Depósito independiente"
                    }
                }) { fuelSupply = it }
                Text("El registro de uso es manual. Tener calefacción no implica que se pueda leer o controlar por OBD.", style = MaterialTheme.typography.bodySmall)
            }
            RadioChoiceGroup("Equipos Victron", EquipmentPresence.entries, victron, !busy, ::equipmentLabel) { victron = it }
            Text("Sin confirmar mantiene la ficha pendiente. Si no tiene Victron, no se buscarán sus equipos.", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            TextButton(onClick = { technicalExpanded = !technicalExpanded }) {
                Text(if (technicalExpanded) "Ocultar ajustes de conexión" else "Ajustes de conexión avanzados")
            }
            if (technicalExpanded) {
            Text("Perfil de comunicación", style = MaterialTheme.typography.titleSmall)

            Row(Modifier.fillMaxWidth().selectable(enabled = !busy && !technicalLocked, selected = profile == VehicleProfile.STANDARD, role = Role.RadioButton, onClick = { if (profile != VehicleProfile.STANDARD) protocol = ObdProtocol.AUTO; profile = VehicleProfile.STANDARD })) { RadioButton(profile == VehicleProfile.STANDARD, onClick = null, enabled = !busy && !technicalLocked); Text("OBD estándar", Modifier.padding(top = 12.dp)) }
            Row(Modifier.fillMaxWidth().selectable(enabled = !busy && !technicalLocked, selected = profile == VehicleProfile.JUMPER_DCU102, role = Role.RadioButton, onClick = { profile = VehicleProfile.JUMPER_DCU102; protocol = ObdProtocol.KWP_FAST })) { RadioButton(profile == VehicleProfile.JUMPER_DCU102, onClick = null, enabled = !busy && !technicalLocked); Text("Jumper DCU102 · explícito", Modifier.padding(top = 12.dp)) }
            Row(Modifier.fillMaxWidth().selectable(enabled = !busy && !technicalLocked, selected = profile == VehicleProfile.FORD_FIESTA_2002, role = Role.RadioButton, onClick = { profile = VehicleProfile.FORD_FIESTA_2002; protocol = ObdProtocol.CAN11_500 })) { RadioButton(profile == VehicleProfile.FORD_FIESTA_2002, onClick = null, enabled = !busy && !technicalLocked); Text("Ford Fiesta 2002–2008 · CAN", Modifier.padding(top = 12.dp)) }
            if (profile == VehicleProfile.FORD_FIESTA_2002) Text("Motor/emisiones por CAN 11 bits a 500 kbit/s. Se verifica el VIN al conectar. Las señales ausentes no se sustituyen por valores calculados.", style = MaterialTheme.typography.bodySmall)
            Text("Conserva DCU102 si ya está verificado para tu Jumper. El VIN no confirma este perfil.", style = MaterialTheme.typography.bodySmall)
            if (profile == VehicleProfile.STANDARD) {
                Text("Automático busca los protocolos y las consultas compatibles al conectar. La selección manual se reserva para comprobar una conexión conocida.", style = MaterialTheme.typography.bodySmall)
                ObdProtocol.entries.forEach { option ->
                    Row(Modifier.fillMaxWidth().selectable(enabled = !busy && !technicalLocked, selected = protocol == option, role = Role.RadioButton, onClick = { protocol = option })) { RadioButton(protocol == option, onClick = null, enabled = !busy && !technicalLocked); Text(option.label, Modifier.padding(top = 12.dp)) }
                }
            }
            }
            Text("El VIN se asocia al confirmar una lectura válida; no se deduce de marca o modelo.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { AsyncActionButton("Guardar vehículo", "Guardando vehículo…", busy, onClick = { onSave(VehicleDraft(name.trim(), make.trim(), model.trim(), year.trim(), owned, profile, protocol, heater == EquipmentPresence.PRESENT, heater, victron, fuelSupply)) }, enabled = !busy && name.isNotBlank() && (year.isBlank() || year.length == 4 && year.all { it.isDigit() })) }, dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancelar") } })
}

@Composable private fun ToggleLine(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f).padding(top = 12.dp))
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

private fun equipmentLabel(value: EquipmentPresence): String = when (value) {
    EquipmentPresence.UNKNOWN -> "Sin confirmar"
    EquipmentPresence.ABSENT -> "No tiene"
    EquipmentPresence.PRESENT -> "Sí tiene"
}
