package com.ingenierosweb.jumper.presentation.organisms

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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType

@Composable internal fun TankSettingsForm(state: AppState, onStop: () -> Unit, onConfigureTank: (Double, Boolean) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val settings = state.tankSettings
    var capacityText by rememberSaveable(settings.capacityLiters) { mutableStateOf(settings.capacityLiters?.toString()?.replace('.', ',') ?: "") }
    var trusted by rememberSaveable(settings.sensorTrusted) { mutableStateOf(settings.sensorTrusted) }
    val capacity = capacityText.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it in 1.0..500.0 }
    val invalidCapacity = capacityText.isNotBlank() && capacity == null
    val changed = capacity != settings.capacityLiters || trusted != settings.sensorTrusted
    val editable = !state.recording && AppOperation.TANK_SAVE !in state.operations
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 48.dp)) {
        Text("Configurar depósito y aforador", Modifier.weight(1f))
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
    }
    if (expanded) {
        InfoLine("Capacidad guardada", settings.capacityLiters?.let { "${number(it)} l" } ?: "Sin configurar")
        InfoLine("Aforador para medir consumo", if (settings.sensorTrusted) "Activado por ti" else "Desactivado")
        if (state.recording) {
            StatusLabel("Finaliza el viaje para cambiar estos ajustes", Modifier.padding(bottom = 12.dp))
            AsyncActionButton("Finalizar y guardar viaje", "Guardando viaje…", AppOperation.STOP_TRIP in state.operations, onStop, Modifier.fillMaxWidth())
        }
        OutlinedTextField(capacityText, { capacityText = it.take(18) }, modifier = Modifier.fillMaxWidth(), enabled = editable,
            label = { Text("Capacidad real del depósito (l)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true, isError = invalidCapacity,
            supportingText = { Text(when {
                invalidCapacity -> "Introduce una capacidad entre 1 y 500 litros."
                trusted && capacity == null -> "Indica la capacidad real para activar el aforador."
                else -> "Usa la capacidad verificada de tu depósito. No se supone un tamaño."
            }) })
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .toggleable(trusted, enabled = editable, role = Role.Switch, onValueChange = { trusted = it })
            .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Aforador fiable", style = MaterialTheme.typography.titleMedium)
                Text("Actívalo solo cuando el sensor esté reparado y comprobado.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(trusted, onCheckedChange = null, enabled = editable)
        }
        AsyncActionButton("Guardar ajustes del depósito", "Guardando ajustes…", AppOperation.TANK_SAVE in state.operations, onClick = { capacity?.let { onConfigureTank(it, trusted) } },
            enabled = !state.recording && capacity != null && changed && AppOperation.REFUEL_SAVE !in state.operations,
            modifier = Modifier.fillMaxWidth())
        Text("Los cambios se aplican al guardar. El contador de tramo funciona aunque no configures el depósito.",
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
