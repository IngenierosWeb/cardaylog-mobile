package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.RemoteControlState

@Composable fun RemoteControlPanel(state: RemoteControlState, enabled: (Boolean) -> Unit, cancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Consultas desde el servidor", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (state.enabled) "Recepción activada" else "Recepción desactivada")
            Switch(checked = state.enabled, onCheckedChange = enabled)
        }
        Text(state.detail)
        Text("Permite consultar datos y solicitar envíos. Requiere autorización específica del servidor.")
        if (state.active != null) OutlinedButton(onClick = cancel) { Text("Cancelar consulta pendiente") }
        state.history.take(5).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
