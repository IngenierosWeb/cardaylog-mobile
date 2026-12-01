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
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.AppOperation
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable internal fun RefuelHistory(state: AppState, onRemoveLastRefuel: () -> Unit) {
    var deleteRequested by remember { mutableStateOf(false) }
    val last = state.refuels.lastOrNull()
    if (AppOperation.REFUEL_DELETE in state.operations) AsyncActionButton("Eliminar", "Eliminando repostaje…", true, {}, Modifier.fillMaxWidth())
    Text("Entradas manuales para el ajuste", style = MaterialTheme.typography.titleLarge)
    if (last == null) Text("Ningún registro de consumo manual. Empieza con un llenado para medir el siguiente periodo.",
        Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    state.refuels.asReversed().forEach { entry ->
        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
            Text(refuelDate(entry.utc), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${number(entry.liters, 2)} l · ${number(entry.odometerKm)} km", Modifier.padding(top = 5.dp), style = MaterialTheme.typography.titleMedium)
            Text(if (entry.full) "Depósito lleno" else "Parcial, pendiente del siguiente lleno", style = MaterialTheme.typography.bodyMedium)
            Text(entry.pricePerLiterEur?.let { "${number(it, 3)} €/l · ${number(entry.totalCostEur, 2)} €" } ?: "Sin precio guardado · gasto desconocido",
                Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (entry.odometerSource == "ecu") "Odómetro de la ECU del motor · ${refuelDate(checkNotNull(entry.odometerReadingUtc))} · puede diferir del cuadro"
                else "Odómetro introducido a mano",
                Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .16f))
    }
    if (last != null) {
        TextButton(onClick = { deleteRequested = true }, enabled = !state.recording && state.operations.none { it == AppOperation.REFUEL_SAVE || it == AppOperation.REFUEL_DELETE },
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Icon(Icons.Outlined.DeleteOutline, null); Spacer(Modifier.width(8.dp)); Text("Eliminar último repostaje")
        }
        Text("Para corregir una entrada, elimina la última y vuelve a añadirla. Se recalculan los periodos y el ajuste.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (deleteRequested && last != null) AlertDialog(onDismissRequest = { deleteRequested = false },
        title = { Text("¿Eliminar el último repostaje?") },
        text = { Text("Se eliminarán los ${number(last.liters, 2)} litros registrados a los ${number(last.odometerKm)} km. El ajuste para próximos viajes se recalculará.") },
        confirmButton = { TextButton(onClick = { deleteRequested = false; onRemoveLastRefuel() }, enabled = !state.recording && state.operations.none { it == AppOperation.REFUEL_SAVE || it == AppOperation.REFUEL_DELETE },
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Eliminar") } },
        dismissButton = { TextButton(onClick = { deleteRequested = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancelar") } })
}

private fun refuelDate(utc: String): String = runCatching {
    DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm", Locale.forLanguageTag("es-ES"))
        .withZone(ZoneId.systemDefault()).format(Instant.parse(utc))
}.getOrElse { utc }
