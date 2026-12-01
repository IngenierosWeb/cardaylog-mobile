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
import com.ingenierosweb.jumper.domain.ConsumptionSegment

@Composable internal fun ConsumptionSegmentPanel(
    segment: ConsumptionSegment?, recording: Boolean = false,
    reset: () -> Unit = {}, compact: Boolean = false
) {
    Text(if (compact) "Tramo actual" else "Contador de tramo", style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
    if (segment == null) {
        Text(if (recording) "Preparando el contador de tramo…" else "Inicia un viaje para contar los litros y kilómetros de un tramo.", Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        if (compact) {
            Text("${number(segment.liters, 2)} l · ${number(segment.distanceKm)} km · ${number(segment.l100Km)} l/100 km",
                Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyLarge)
        } else {
            MetricPair("Litros usados en el tramo", number(segment.liters, 2), "l",
                "Distancia ${segment.distanceSource ?: "registrada"} del tramo", number(segment.distanceKm), "km")
            MetricPair("Media del tramo", number(segment.l100Km), "l/100 km",
                "Cobertura de combustible", number(segment.coveragePercent, 0), "%")
        }
        Text("${if (compact) "Cobertura ${number(segment.coveragePercent, 0)} % · " else "Origen: "}${if (segment.calibrated) "Consumo ajustado" else "Consumo registrado"} · distancia ${segment.distanceSource ?: "sin validar"}",
            Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!compact || segment.l100Km == null) Text(segment.message, Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (!compact) Text("Incluye el combustible gastado parado. La media necesita 0,1 km, cobertura de combustible ≥80 % y distancia ≥98 %. La estimación de combustible requiere calibración real.",
        Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (recording) {
        TextButton(reset, modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(Icons.Outlined.RestartAlt, null); Spacer(Modifier.width(8.dp)); Text("Reiniciar tramo")
        }
        if (!compact) Text("Conserva el viaje y todas sus lecturas. También reinicia la base del nivel del depósito.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
