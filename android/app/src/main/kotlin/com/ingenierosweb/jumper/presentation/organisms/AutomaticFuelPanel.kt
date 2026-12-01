package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState

@Composable internal fun AutomaticFuelPanel(state: AppState, confirmPetrolEngine: (Int) -> Unit) {
    Text("Consumo automático", style = MaterialTheme.typography.titleMedium)
    Text(state.fuelSelectionStatus)
    val identity = state.fuelConnectionIdentity
    identity?.let { Text("ECU ${it.ecu} · CALID ${it.calibration.ifBlank { "sin respuesta actual" }}") }
    state.confirmedFuelEngine?.let {
        Text("${it.displacementCc} cm³ · gasolina")
        Text(it.evidence, style = MaterialTheme.typography.bodySmall)
    }
    Text("Las estimaciones usan AFR 14,7 y densidad 745 g/l; MAP supone eficiencia volumétrica del 85 %. La cobertura mide disponibilidad, no exactitud. No se deduce corte de inyección.", style = MaterialTheme.typography.bodySmall)
    Text("Los ajustes históricos de otras fuentes no se aplican al consumo automático.", style = MaterialTheme.typography.bodySmall)
    var expanded by remember(state.activeVehicle?.id) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) { Text("Confirmar o corregir motor") }
    if (expanded) {
        var cc by remember(identity) { mutableStateOf("") }
        var petrol by remember(identity) { mutableStateOf(false) }
        Text("Introduce P.1 de la ficha técnica y confirma gasolina en P.3. Los motores diésel no usan estas estimaciones.")
        OutlinedTextField(value = cc, onValueChange = { cc = it.take(5) }, label = { Text("Cilindrada (cm³)") }, singleLine = true)
        Row { Checkbox(checked = petrol, onCheckedChange = { petrol = it }); Text("P.3 indica gasolina", modifier = Modifier.padding(top = 12.dp)) }
        Button(onClick = { cc.toIntOrNull()?.let(confirmPetrolEngine) }, enabled = petrol && cc.toIntOrNull() in 500..9000 &&
            state.identityConfirmed && identity?.calibration?.isNotBlank() == true && !state.recording) { Text("Guardar motor y reconectar") }
        if (state.recording) Text("Detén el viaje para corregir la motorización.")
    }
}
