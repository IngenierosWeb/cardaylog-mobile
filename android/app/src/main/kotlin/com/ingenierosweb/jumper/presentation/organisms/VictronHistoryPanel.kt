package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.VictronState
import com.ingenierosweb.jumper.domain.VictronDeviceKind
import com.ingenierosweb.jumper.presentation.molecules.Disclosure
import java.text.DateFormat
import java.util.Date

@Suppress("UNUSED_PARAMETER")
@Composable fun VictronHistoryPanel(state: VictronState, onImport: (VictronDeviceKind, String) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text("Archivo histórico", style = MaterialTheme.typography.titleMedium)
        Text("El histórico se descarga directamente de los equipos guardados. No necesitas exportar ni elegir archivos.",
            style = MaterialTheme.typography.bodyMedium)
        Text("Cada bloque descargado se conserva en el móvil. Con el envío al servidor activado, se sube automáticamente y se reintenta cuando vuelve internet.",
            style = MaterialTheme.typography.bodySmall)
        Text("Consulta el estado de subida en Diagnóstico → Archivo privado.", style = MaterialTheme.typography.bodySmall)
        if (state.historyImports.isNotEmpty()) {
            Disclosure("archivos conservados de versiones anteriores") {
                state.historyImports.sortedByDescending { it.importedEpochMs }.take(5).forEach { item ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(item.fileName, style = MaterialTheme.typography.bodyMedium)
                        Text("${item.kind.label} · ${item.equipmentName} · ${item.rowCount} filas", style = MaterialTheme.typography.bodySmall)
                        Text("Guardado: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(item.importedEpochMs))}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
