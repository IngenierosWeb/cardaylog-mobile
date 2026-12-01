package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.VictronState
import com.ingenierosweb.jumper.application.CloudArchiveState
import com.ingenierosweb.jumper.presentation.molecules.VictronSyncProgress
import com.ingenierosweb.jumper.domain.*
import com.ingenierosweb.jumper.presentation.molecules.Disclosure
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable fun VictronPanel(
    state: VictronState,
    onSave: (String, String, VictronDeviceKind, String) -> Unit,
    onRemove: (String) -> Unit,
    onEnabled: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onImportHistory: (VictronDeviceKind, String) -> Unit = { _, _ -> },
    archiveState: CloudArchiveState? = null,
) {
    var editing by remember(state.vehicleId) { mutableStateOf(false) }
    var address by remember(state.vehicleId) { mutableStateOf("") }
    var name by remember(state.vehicleId) { mutableStateOf("") }
    var kind by remember(state.vehicleId) { mutableStateOf(VictronDeviceKind.SMART_SHUNT) }
    // Advertising credentials must never enter saved UI state or diagnostic exports.
    var key by remember(state.vehicleId) { mutableStateOf("") }
    var removal by remember(state.vehicleId) { mutableStateOf<VictronDevice?>(null) }
    val historyBusy = state.devices.any { it.historyBusy }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Energía Victron", style = MaterialTheme.typography.titleLarge)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Sincronización automática", Modifier.weight(1f))
            Switch(checked = state.enabled, onCheckedChange = onEnabled)
        }
        Text(state.message, style = MaterialTheme.typography.bodyMedium)
        Text("Histórico y datos actuales de este vehículo. Funciona con el motor apagado; el móvil debe estar cerca de tus equipos.",
            style = MaterialTheme.typography.bodySmall)
        if (state.devices.isNotEmpty()) {
            Disclosure("primera conexión y emparejamiento") {
                Text("La primera vez, Android puede pedir el PIN Bluetooth del equipo. Si no conecta, cierra VictronConnect y reintenta aquí.",
                    style = MaterialTheme.typography.bodySmall)
                Text("La clave de Instant Readout es opcional para recibir anuncios en tiempo real. No hace falta para descargar el histórico por Bluetooth.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        state.devices.forEach { row ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(row.device.name, style = MaterialTheme.typography.titleMedium)
                    Text(row.device.kind.label, style = MaterialTheme.typography.bodySmall)
                    VictronSyncProgress(row, archiveState, archiveState?.victronDevices?.firstOrNull {
                        it.vehicleId == state.vehicleId && it.address == row.device.address
                    })
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("Tiempo real: ${row.status}", style = MaterialTheme.typography.bodySmall)
                    row.reading?.let { reading ->
                        val m = reading.measurements
                        Text("Última muestra: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(reading.receivedEpochMs))}",
                            style = MaterialTheme.typography.bodySmall)
                        Text("Batería ${metric(m.batteryVoltageV, "V")} · ${metric(m.batteryCurrentA, "A")}")
                        Text("Potencia batería · calculada V×I: ${metric(m.batteryPowerW, "W")}")
                        if (row.device.kind == VictronDeviceKind.SMART_SHUNT) {
                            Text("Carga ${metric(m.stateOfChargePercent, "%")} · Consumido ${metric(m.consumedAh, "Ah")}")
                            Text("Autonomía: ${m.remainingMinutes?.let { "$it min" } ?: "No disponible"}")
                            Text("Alarmas: ${alarmText(m.alarmReason)}")
                            m.auxiliaryVoltageV?.let { Text("Batería auxiliar: ${metric(it, "V")}") }
                            m.midpointVoltageV?.let { Text("Punto medio: ${metric(it, "V")}") }
                            m.temperatureC?.let { Text("Temperatura: ${metric(it, "°C")}") }
                        } else {
                            Text("Solar ${m.solarPowerW?.let { "$it W" } ?: "No disponible"} · Hoy ${metric(m.yieldTodayKwh, "kWh")}")
                            Text("Estado: ${chargeState(m.deviceState)} · Error: ${m.chargerError?.toString() ?: "No disponible"}")
                            Text("Salida de carga: ${metric(m.loadCurrentA, "A")}")
                        }
                        Disclosure("datos técnicos del anuncio") {
                            Text("Bluetooth: ${row.device.address}", style = MaterialTheme.typography.bodySmall)
                            Text("Modelo: ${m.modelId} · Contador: ${m.counter}", style = MaterialTheme.typography.bodySmall)
                            Text("Señal: ${reading.rssiDbm} dBm · Modo auxiliar: ${m.auxiliaryMode?.toString() ?: "No disponible"}",
                                style = MaterialTheme.typography.bodySmall)
                            Text("Payload descifrado (hex): ${m.rawPayloadHex ?: "No disponible"}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            address = row.device.address; name = row.device.name; kind = row.device.kind; key = ""; editing = true
                        }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Editar equipo") }
                        TextButton(onClick = { removal = row.device }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Quitar") }
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { address = ""; name = ""; key = ""; editing = true },
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Añadir equipo") }
            if (state.enabled) OutlinedButton(onClick = onRefresh, enabled = !historyBusy,
                modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (historyBusy) "Sincronizando…" else "Sincronizar ahora")
            }
        }
        if (editing) {
            Text("Indica la dirección Bluetooth que aparece en VictronConnect. Con la sincronización activada, el histórico se descargará automáticamente cuando el equipo esté cerca.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(address, { address = it }, label = { Text("Dirección MAC") },
                placeholder = { Text("AA:BB:CC:DD:EE:FF") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(name, { name = it }, label = { Text("Nombre del equipo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VictronDeviceKind.entries.forEach { option ->
                    FilterChip(selected = kind == option, onClick = { kind = option }, label = { Text(option.label) })
                }
            }
            Text("Android puede pedir el PIN del equipo en la primera conexión. No lo escribas en el campo de Instant Readout.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(key, { key = it }, label = { Text("Clave de Instant Readout (opcional)") },
                supportingText = { Text("Solo para anuncios en tiempo real: 32 dígitos de VictronConnect. En blanco conserva la clave que ya tuvieras guardada.") },
                isError = key.isNotBlank() && !key.trim().matches(Regex("[0-9A-Fa-f]{32}")),
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                singleLine = true, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onSave(address, name, kind, key); key = "" },
                    enabled = address.isNotBlank() && name.isNotBlank() && (key.isBlank() || key.trim().matches(Regex("[0-9A-Fa-f]{32}"))),
                    modifier = Modifier.heightIn(min = 48.dp)) { Text("Guardar equipo") }
                TextButton(onClick = { key = ""; editing = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancelar") }
            }
        }
        VictronHistoryPanel(state, onImportHistory)
    }
    removal?.let { device ->
        AlertDialog(onDismissRequest = { removal = null }, title = { Text("Quitar ${device.name}") },
            text = { Text("Se deja de recibir este equipo y se elimina su clave guardada. Las lecturas anteriores se conservan.") },
            confirmButton = { TextButton(onClick = { onRemove(device.address); removal = null }) { Text("Quitar equipo") } },
            dismissButton = { TextButton(onClick = { removal = null }) { Text("Cancelar") } })
    }
}

private fun metric(value: Double?, unit: String): String = value?.let { "${String.format(Locale.getDefault(), "%.2f", it)} $unit" } ?: "No disponible"
private fun chargeState(value: Int?): String = when (value) {
    null -> "No disponible"; 0 -> "Apagado"; 1 -> "Bajo consumo"; 2 -> "Fallo"; 3 -> "Carga inicial"
    4 -> "Absorción"; 5 -> "Flotación"; 6 -> "Almacenamiento"; 7 -> "Ecualización"; 252 -> "Control externo"; else -> "Código $value"
}
private fun alarmText(mask: Int?): String {
    if (mask == null) return "No disponible"
    if (mask == 0) return "Sin alarmas"
    val labels = listOf(1 to "Tensión baja", 2 to "Tensión alta", 4 to "Carga baja", 8 to "Tensión auxiliar baja",
        16 to "Tensión auxiliar alta", 32 to "Temperatura baja", 64 to "Temperatura alta", 128 to "Punto medio")
    return labels.filter { mask and it.first != 0 }.map { it.second }.let { known ->
        (known + if (mask and 0xff00 != 0) listOf("Máscara 0x${mask.toString(16)}") else emptyList()).joinToString(", ")
    }
}
