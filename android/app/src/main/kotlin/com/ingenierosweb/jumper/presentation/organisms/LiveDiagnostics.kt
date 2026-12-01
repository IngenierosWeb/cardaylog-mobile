package com.ingenierosweb.jumper.presentation.organisms

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.domain.EngineProtocol
import com.ingenierosweb.jumper.domain.Reading
import com.ingenierosweb.jumper.domain.StandardSignalDisplay
import com.ingenierosweb.jumper.domain.EcuIdentityDisplay
import com.ingenierosweb.jumper.presentation.atoms.number
import com.ingenierosweb.jumper.presentation.molecules.InfoLine
import com.ingenierosweb.jumper.presentation.molecules.Disclosure
import kotlinx.coroutines.delay

@Composable internal fun LiveDiagnostics(state: AppState, onConnect: () -> Unit) {
    val now = liveReadingClock()
    Text("Datos en vivo", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    LiveSessionStatus(state, onConnect)
    Text("Puedes consultar las señales sin iniciar un viaje. Cada valor conserva su origen y la antigüedad de la lectura.",
        Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
    if (state.readings.isEmpty()) {
        Text("Todavía no hay señales recibidas. Conecta el adaptador y verifica el vehículo; solo aparecerán los valores que respondan.",
            Modifier.padding(vertical = 12.dp))
    }
    state.readings.toSortedMap().forEach { (key, reading) ->
        LiveReadingLine(key, reading, state.readingSources[key], now, state.vehicleSessionActive && state.identityConfirmed)
    }
}

@Composable internal fun LiveEcuPanel(state: AppState, onConnect: () -> Unit) {
    val now = liveReadingClock()
    Text("Centralitas", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    LiveSessionStatus(state, onConnect)
    ModuleHistoryPanel(state)
    Text("Direcciones observadas en la conexión actual o guardadas de una sesión anterior. Este inventario no representa todas las centralitas instaladas ni identifica su función.",
        Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
    if (state.ecuInventory.isEmpty()) {
        Text("Todavía no hay direcciones detectadas o guardadas para este vehículo.", Modifier.padding(vertical = 12.dp))
    }
    state.ecuInventory.sortedBy { it.ecu }.forEach { ecu ->
        OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(diagnosticEcuName(state, ecu.ecu), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(EcuIdentityDisplay.describe(state.activeVehicle, state.ecuIdentification, ecu.ecu).evidence,
                    style = MaterialTheme.typography.bodySmall)
                Text("ECU ${ecu.ecu}", style = MaterialTheme.typography.labelLarge)
                Text("Última respuesta: ${readingAge(ecu.lastSeenElapsedMs, now, state.vehicleSessionActive && state.identityConfirmed)}",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                Text("${ecu.supportedCommands.size} consultas anunciadas · ${ecu.observedCommands.size} consultas respondidas",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                if (ecu.supportedCommands.isNotEmpty()) Disclosure("Capacidades de ECU ${ecu.ecu}") {
                    Text(ecu.supportedCommands.sorted().joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    Text("Se muestran valores de las señales con un decodificador compatible. Una capacidad anunciada puede no entregar datos en las condiciones actuales.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (ecu.readings.isEmpty()) {
                    Text("Ha respondido, pero todavía no hay valores en vivo decodificados para esta dirección.",
                        Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium)
                }
                ecu.readings.toSortedMap().forEach { (key, reading) ->
                    LiveReadingLine(key, reading, ecu.ecu, now, state.vehicleSessionActive && state.identityConfirmed)
                }
            }
        }
    }
}

@Composable private fun LiveSessionStatus(state: AppState, onConnect: () -> Unit) {
    val connected = state.vehicleSessionActive && state.identityConfirmed
    Text(if (connected) "Sesión conectada · ${state.connection}" else "Sin sesión en vivo · ${state.connection}",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    if (!state.vehicleSessionActive) {
        OutlinedButton(onClick = onConnect, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)) {
            Text("Conectar con este vehículo")
        }
    }
}

@Composable private fun LiveReadingLine(key: String, reading: Reading, source: String?, now: Long, connected: Boolean) {
    val label = reading.label ?: StandardSignalDisplay.label(key) ?: EngineProtocol.label(key).takeUnless { it == key } ?: "Señal sin nombre identificado"
    val unit = reading.unit.takeIf { it.isNotBlank() } ?: "(unidad no informada)"
    InfoLine(label, StandardSignalDisplay.value(reading) ?: "${number(reading.value)} $unit")
    if (label == "Señal sin nombre identificado") Disclosure("Detalle técnico de la señal") {
        Text("Identificador recibido: $key. No hay una descripción verificada para esta señal.", style = MaterialTheme.typography.bodySmall)
    }
    val origin = if (key == "adapter_voltage") "Origen: adaptador"
        else source?.let { "Origen: ECU $it" } ?: "Origen no identificado"
    Text("$origin · ${readingAge(reading.elapsedMs, now, connected)}",
        Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    HorizontalDivider()
}

@Composable private fun liveReadingClock(): Long {
    val now by produceState(SystemClock.elapsedRealtime()) {
        while (true) {
            value = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    return now
}

private fun readingAge(elapsedMs: Long, now: Long, connected: Boolean): String {
    if (elapsedMs <= 0) return "Guardada de una sesión anterior"
    val age = now - elapsedMs
    if (age < 0) return "Antigüedad no disponible"
    val seconds = age / 1_000
    return if (connected && age <= 15_000) "Recibida hace ${seconds} s"
    else "Última lectura hace ${seconds} s · sin actualizar"
}

/** A response address alone never identifies the ECU's role. */
internal fun diagnosticEcuName(state: AppState, ecu: String): String =
    EcuIdentityDisplay.describe(state.activeVehicle, state.ecuIdentification, ecu).name
