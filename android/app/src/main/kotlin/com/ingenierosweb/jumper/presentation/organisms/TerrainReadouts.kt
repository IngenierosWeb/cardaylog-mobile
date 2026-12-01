package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import com.ingenierosweb.jumper.domain.TerrainSnapshot

@Composable internal fun TerrainReadouts(terrain: TerrainSnapshot?, stale: Boolean = false) {
    Text("Relieve", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleLarge)
    val hasElevation = terrain != null && (terrain.altitudeM != null || terrain.profile.isNotEmpty())
    if (!hasElevation) {
        Text("Sin altitud registrada", Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    terrain!!
    if (stale) Text("Última posición GPS, sin actualización reciente.", Modifier.padding(top = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    MetricPair("Altitud ${terrain.altitudeReference}", number(terrain.altitudeM, 0), "m",
        "Pendiente estimada", number(terrain.gradePercent), "%")
    Text("${terrain.slopeLabel} · precisión vertical ${terrain.verticalAccuracyM?.let { "±${number(it, 0)} m" } ?: "no disponible"}",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    MetricPair("Subida acumulada", number(terrain.ascentM, 0), "m", "Bajada acumulada", number(terrain.descentM, 0), "m")
    Text("Relieve válido en ${number(terrain.elevationCoverageKm)} km. La pendiente se estima con el GPS y puede faltar si la precisión es insuficiente.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
