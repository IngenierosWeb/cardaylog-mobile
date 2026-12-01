package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.domain.ParkedFuelSnapshot
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable internal fun ParkedFuelPanel(snapshot: ParkedFuelSnapshot, sensorTrusted: Boolean) {
    Text("Bajada de depósito en parado", style = MaterialTheme.typography.titleLarge)
    Text("La calefacción puede gastar gasoil aunque el vehículo no recorra kilómetros.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!sensorTrusted) {
        Text("Medición no disponible: el aforador está desactivado hasta que esté reparado y comprobado.",
            Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
    } else {
        Text(snapshot.status, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
    }
    val change = snapshot.lastChange
    if (change != null) {
        Spacer(Modifier.height(12.dp))
        InfoLine("Última comparación guardada", "≈ ${number(change.liters, 2)} l")
        InfoLine("Desde", parkedFuelDate(change.from.utc))
        InfoLine("Hasta", parkedFuelDate(change.to.utc))
        Text("Resultado orientativo, de origen sin confirmar. No es una lectura actual ni demuestra por sí solo que lo haya gastado la calefacción.",
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else if (sensorTrusted) {
        Text("Todavía no hay una bajada comparable guardada.", Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val baseline = snapshot.baseline
    if (sensorTrusted && baseline != null) {
        InfoLine("Nivel de referencia guardado", parkedFuelDate(baseline.utc))
    }
    Text("Al reconectar se compara un nivel estable con el guardado y los kilómetros del vehículo. No se mide lo ocurrido mientras el móvil está desconectado; una variación del sensor o de la inclinación también puede cambiar el nivel.",
        Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun parkedFuelDate(utc: String): String = runCatching {
    DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm", Locale.forLanguageTag("es-ES"))
        .withZone(ZoneId.systemDefault()).format(Instant.parse(utc))
}.getOrElse { utc }
