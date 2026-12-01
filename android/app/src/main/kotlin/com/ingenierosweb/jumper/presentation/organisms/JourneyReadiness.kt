package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.ConnectionPhase

@Composable internal fun JourneyReadiness(state: AppState) {
    val title = when {
        state.connectionStatus.phase == ConnectionPhase.VIN_UNAVAILABLE -> "La ECU responde · falta el VIN"
        state.connectionStatus.phase == ConnectionPhase.WAITING_VIN -> "Esperando el VIN del vehículo"
        state.monitoringPaused -> "Detección automática pausada"
        state.observingAutomatically -> "Detección automática activa"
        else -> "Detección automática inactiva"
    }
    val next = when {
        state.linkedAddress == null -> "Vincula OpenDiag desde la cabecera para preparar el registro."
        state.activeVehicle == null -> "Elige un vehículo desde la cabecera antes de registrar."
        state.connectionStatus.phase == ConnectionPhase.VIN_UNAVAILABLE -> "Hay comunicación con el vehículo, pero todavía no ha devuelto un VIN válido. La búsqueda continuará automáticamente. El viaje necesita una identidad verificada."
        state.connectionStatus.phase == ConnectionPhase.WAITING_VIN -> "El adaptador está conectado. La identificación se reintentará automáticamente; si el vehículo está apagado, puedes dejarlo en espera. El viaje necesita un VIN leído y verificado."
        !state.identityConfirmed -> "Conecta para leer el VIN y confirmar el vehículo en Garaje antes de registrar."
        state.monitoringPaused -> "Pulsa Conectar en la cabecera para reactivar la detección, o inicia un viaje si la ECU está lista."
        state.connectionStatus.phase == ConnectionPhase.ERROR -> "La conexión no se ha completado. Revisa los detalles de la cabecera y vuelve a conectar."
        state.connectionStatus.phase == ConnectionPhase.ENGINE_REJECTED -> "La ECU responde, pero no ha permitido obtener datos del motor. El registro espera una lectura válida; revisa los detalles de conexión."
        !state.connectionStatus.isReady -> "Esperando comunicación válida con el motor. El inicio manual estará disponible cuando la ECU esté lista."
        state.observingAutomatically -> "El viaje se iniciará solo cuando el motor esté en marcha y empieces a circular. También puedes iniciarlo ahora."
        else -> "La ECU está lista. Puedes iniciar un viaje manual; la detección automática no está activa."
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(next, style = MaterialTheme.typography.bodyMedium)
            state.autoRecordingStatus?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Text("El inicio sin abrir la app se configura en Diagnóstico y requiere permisos de Android.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
