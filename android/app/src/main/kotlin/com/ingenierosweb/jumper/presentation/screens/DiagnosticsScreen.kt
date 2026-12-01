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
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import com.ingenierosweb.jumper.R
import com.ingenierosweb.jumper.BuildConfig
import com.ingenierosweb.jumper.presentation.DiagnosticsActions

@Composable internal fun DiagnosticsScreen(state: AppState, actions: DiagnosticsActions, onPair: () -> Unit, backgroundAllowed: Boolean, bluetoothAllowed: Boolean, onDisconnect: () -> Unit, archive: @Composable () -> Unit = {}) {
    Text("Diagnóstico de ${state.activeVehicle?.name ?: "sesión sin identificar"}",
        style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 12.dp))
    val uriHandler = LocalUriHandler.current
    var documentationError by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var trace by remember { mutableStateOf(false) }
    FaultReportPanel(state, actions.scanFaults, onDisconnect)
    ModuleHistoryPanel(state)
    EcuIdentificationPanel(state)
    Spacer(Modifier.height(24.dp))
    archive()
    Spacer(Modifier.height(16.dp))
    Text("Conexión y registro", style = MaterialTheme.typography.titleLarge)
    InfoLine("Aplicación", "${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}")
    InfoLine("Enlace", if (bluetoothAllowed) "BLE · Nordic UART" else "Permiso Bluetooth pendiente")
    state.detectedProtocol?.let { InfoLine("Protocolo en esta conexión", it.label) }
    state.adapterFirmware?.let { InfoLine("Última identificación del adaptador", it) }
    state.adapterFirmwareReadUtc?.let { InfoLine("Leída", localDateLabel(it)) }
    InfoLine("Lecturas de la sesión", state.samples.toString())
    InfoLine("Errores registrados", state.errorCount.toString())
    InfoLine("Ritmo de lecturas", "${number(state.telemetryRateHz)} Hz")
    InfoLine("Satélites usados / visibles", "${state.satellitesUsed ?: "—"} / ${state.satellitesVisible ?: "—"}")
    InfoLine("Precisión horizontal", state.gpsAccuracy?.let { "±${number(it.toDouble(), 0)} m" } ?: "Sin posición")
    InfoLine("Precisión vertical", state.terrain.verticalAccuracyM?.let { "±${number(it, 0)} m" } ?: "Sin dato")
    InfoLine("Referencia de altura", state.terrain.altitudeReference)
    InfoLine("Barómetro del móvil", state.pressureHpa?.let { "${number(it)} hPa" } ?: "No disponible")
    InfoLine("Batería del móvil", state.phoneBatteryPercent?.let { "$it %" } ?: "Sin dato")
    if (state.unsupportedSignals.isNotEmpty()) {
        Text("Consultas no disponibles: ${state.unsupportedSignals.sorted().joinToString()}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(16.dp))
    SignalReadings(state)
    Spacer(Modifier.height(20.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Inicio sin abrir la app", style = MaterialTheme.typography.titleMedium)
            Text("Detectar tu OpenDiag vinculado en segundo plano", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(state.autoStart, actions.automatic)
    }
    Text("Al abrir la app con el adaptador vinculado y los permisos concedidos, espera al motor y al movimiento para iniciar el viaje. Las paradas breves conservan el mismo viaje y pausan el tiempo en movimiento. El viaje automático se guarda tras 30 min de parada continua. Para iniciar sin abrir la app, Android necesita ubicación «Permitir siempre».",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    StatusLabel(if (backgroundAllowed) "Ubicación automática permitida" else "Inicio de GPS automático pendiente de permiso")
    TextButton(actions.settings) { Icon(Icons.Outlined.Settings, null); Spacer(Modifier.width(8.dp)); Text("Permisos y batería de la app") }
    state.backgroundReadiness?.let { report ->
        Spacer(Modifier.height(16.dp))
        BackgroundReadinessPanel(report, actions.repairBackground)
    }
    Disclosure("compatibilidad del adaptador") {
        Text("El OpenDiag ESP32-S3 documentado usa BLE y no dispone de Bluetooth clásico. El emparejamiento se realiza también por BLE. Si el adaptador apaga su radio al dormir, el móvil no puede despertarla por Bluetooth.")
        Text("La lectura genérica cubre motor y emisiones EOBD. Otros módulos necesitan su perfil y consultas compatibles; una consulta sin códigos no acredita que todo el vehículo esté libre de fallos.")
    }
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
    Text("Enviar contexto de una prueba", style = MaterialTheme.typography.titleLarge)
    Text("El ZIP incluye logs, errores, tramas OBD y sesiones GPS. Contiene ubicaciones. No incluye la clave de firma.",
        Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(note, { note = it.take(1000) }, Modifier.fillMaxWidth(), label = { Text("Qué estabas probando") }, minLines = 2)
    AsyncActionButton("Añadir nota al diagnóstico", "Guardando nota…", AppOperation.NOTE_SAVE in state.operations, { actions.note(note) }, enabled = note.isNotBlank())
    AsyncActionButton("Guardar ZIP de diagnóstico", "Preparando ZIP…", AppOperation.EXPORT in state.operations, actions.save, Modifier.fillMaxWidth())
    AsyncActionButton("Compartir ZIP", "Preparando ZIP…", AppOperation.EXPORT in state.operations, actions.share, Modifier.fillMaxWidth().padding(top = 10.dp))
    Text("Las sesiones se conservan en este móvil. Exporta las pruebas que quieras guardar también fuera de la app.", Modifier.padding(top = 10.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TextButton({ trace = !trace }) { Text(if (trace) "Ocultar última traza" else "Ver última traza") }
    if (trace) Text(state.lastTrace, style = MaterialTheme.typography.bodySmall)
    TextButton(onPair, enabled = !state.recording && AppOperation.PAIR !in state.operations) { Text("Vincular o cambiar OpenDiag") }
    HorizontalDivider(Modifier.padding(vertical = 16.dp))
    Text("Ayuda y privacidad", style = MaterialTheme.typography.titleLarge)
    TextButton(onClick = { documentationError = runCatching { uriHandler.openUri("https://furgo.ingenierosweb.co/guide") }.isFailure }) {
        Text("Guía de CarDayLog")
    }
    TextButton(onClick = { documentationError = runCatching { uriHandler.openUri("https://furgo.ingenierosweb.co/privacy") }.isFailure }) {
        Text("Privacidad y datos del vehículo")
    }
    if (documentationError) Text("No se pudo abrir el navegador. Puedes consultar la guía y la privacidad en furgo.ingenierosweb.co.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}
