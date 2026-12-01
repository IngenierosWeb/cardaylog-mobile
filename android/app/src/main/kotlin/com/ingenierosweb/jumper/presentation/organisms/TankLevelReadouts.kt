package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import com.ingenierosweb.jumper.domain.TankLevelSnapshot

@Composable internal fun TankLevelReadouts(
    level: TankLevelSnapshot, rawPercent: Double? = level.rawPercent,
    stale: Boolean = false, historical: Boolean = false
) {
    Text(if (historical) "Última variación del depósito guardada" else "Variación del depósito", style = MaterialTheme.typography.titleLarge)
    StatusLabel(if (stale) "Registro de nivel caducado" else level.status, Modifier.padding(top = 10.dp))
    if (stale) Text("Sin una lectura de nivel en los últimos 30 s. Los valores de abajo son los últimos registrados.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    InfoLine("Sensor bruto, informativo", rawPercent?.let { "${number(it)} %" } ?: "Sin lectura registrada")
    if (level.startPercent != null) {
        InfoLine("Base estable entre paradas", "${number(level.startPercent)} %")
        InfoLine("Último nivel estable", "${number(level.stablePercent)} %")
    }
    if (level.usedLiters != null || level.distanceKm != null || level.l100Km != null) {
        MetricPair("Litros orientativos", number(level.usedLiters, 2), "l",
            "Distancia entre puntos", number(level.distanceKm), "km")
        InfoLine("Media entre puntos estables", "${number(level.l100Km)} l/100 km")
    }
    if (level.startDistanceKm != null && level.endDistanceKm != null) {
        Text("Puntos estables a los ${number(level.startDistanceKm)} y ${number(level.endDistanceKm)} km del viaje.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text("Mide la caída de nivel entre paradas, no el viaje completo ni el consumo instantáneo. Los litros son orientativos por la inclinación, la forma del depósito y la precisión del sensor.",
        Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!historical) Text("La base necesita al menos 20 s parado y tres lecturas estables con velocidad reciente. La media requiere una caída de 2 puntos y al menos 1 km entre paradas.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
