package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.VehicleRefuelHistoryEntry
import com.ingenierosweb.jumper.presentation.molecules.Disclosure
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class VehicleRefuelHistoryRow(val entry: VehicleRefuelHistoryEntry, val attachments: List<Pair<String, String>>)

@Composable internal fun VehicleHistoryRequestStatus(busy: String?, feedback: String?, cancel: () -> Unit) {
    if (busy != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(busy)
        TextButton(onClick = cancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancelar") }
    }
    feedback?.let { Text(it, Modifier.padding(vertical = 8.dp)) }
}

@Composable internal fun VehicleRefuelsPanel(rows: List<VehicleRefuelHistoryRow>, error: String?, enabled: Boolean,
    refresh: () -> Unit, open: (String, Boolean) -> Unit, loading: Boolean = false, emptyVerified: Boolean = false) {
    Text("Repostajes", style = MaterialTheme.typography.titleLarge)
    if (rows.isEmpty()) Text(when {
        loading -> "Leyendo el historial de repostajes…"
        error != null -> "No se pudo completar la lectura del historial. Los originales y las copias anteriores se conservan."
        emptyVerified -> "No hay registros de repostaje en el historial consultado para este vehículo."
        else -> "No hay una copia del historial de repostajes disponible en este móvil. Actualiza cuando tengas conexión."
    })
    else {
        Text("${rows.size} registros · ${historyNumber(rows.sumOf { it.entry.liters }, 2)} l")
        val known = rows.mapNotNull { it.entry.paidCents }
        val missing = rows.size-known.size
        Text(when { known.isEmpty() -> "Importe no indicado"; missing > 0 -> "Total conocido: ${historyMoney(known.sum())} · $missing sin importe";
            else -> "Importes documentados: ${historyMoney(known.sum())}" }, style = MaterialTheme.typography.titleMedium)
    }
    OutlinedButton(onClick = refresh, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Actualizar historial") }
    error?.let { Text(it) }
    rows.forEach { row ->
        val entry = row.entry
        ElevatedCard(Modifier.fillMaxWidth().padding(vertical = 8.dp), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(entry.dateTime?.let(::historyDate) ?: "Fecha pendiente", style = MaterialTheme.typography.titleMedium)
                Text(entry.odometerKm?.let { "${historyNumber(it, 0)} km" } ?: "Kilómetros pendientes")
                Text("${historyNumber(entry.liters, 2)} l" + (entry.paidCents?.let { " · ${historyMoney(it)} pagados" } ?: " · Importe pendiente"), style = MaterialTheme.typography.titleLarge)
                Text(when (entry.full) { true -> "Depósito completo"; false -> "Repostaje parcial"; null -> "Depósito completo sin confirmar" })
                if (entry.missingFields.isNotEmpty()) Text("Registro con datos pendientes: ${entry.missingFields.joinToString(", ")}")
                entry.approximateDistanceSinceKm?.let { Text("Aportado como repostaje de hace unos ${historyNumber(it, 0)} km; no es el odómetro.") }
                entry.pricePerLiterEur?.let { Text("Precio del surtidor: ${historyNumber(it, 3)} €/l") }
                entry.discountCents?.let { discount -> Text("Bruto: ${entry.grossCents?.let(::historyMoney) ?: "sin indicar"} · Descuento: ${historyMoney(discount)}") }
                entry.fuelGrade?.let { Text(it) }; entry.station?.let { Text(it) }
                row.attachments.forEach { attachment ->
                    OutlinedButton(onClick = { open(attachment.first, false) }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(when { attachment.second.contains("ticket", true) -> "Abrir ticket original"; attachment.second.contains("cuadro", true) -> "Abrir foto del cuadro"; attachment.second.contains("surtidor", true) -> "Abrir foto del surtidor"; else -> "Abrir foto original" })
                    }
                }
                if (entry.imported && row.attachments.isEmpty()) Text("Las fotos aún no están guardadas. Actualiza con conexión para abrirlas y conservarlas sin conexión.", style = MaterialTheme.typography.bodySmall)
                if (entry.notes.isNotEmpty() || entry.imported) Disclosure("Detalles del registro") {
                    entry.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (entry.imported) Text("Aportado al expediente. No modifica la calibración ni los contadores de consumo.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable internal fun VehicleMaintenancePanel(rows: List<VehicleHistoryRow>, error: String?, enabled: Boolean,
    refresh: () -> Unit, open: (String, Boolean) -> Unit, loading: Boolean = false, emptyVerified: Boolean = false) {
    Text("Mantenimiento e ITV", style = MaterialTheme.typography.titleLarge)
    if (rows.isNotEmpty()) Text("${rows.size} documentos e inspecciones")
    val amounts = rows.filter { it.entry.countedInTotal }.mapNotNull { it.entry.totalCents }
    if (rows.isNotEmpty()) {
        Text(if (amounts.isEmpty()) "Importes no indicados" else "Importes documentados: ${historyMoney(amounts.sum())}", style = MaterialTheme.typography.titleMedium)
        Text("Incluye gastos administrativos acreditados; los documentos complementarios no se suman otra vez.", style = MaterialTheme.typography.bodySmall)
    }
    OutlinedButton(onClick = refresh, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Actualizar historial") }
    error?.let { Text(it) }
    if (rows.isEmpty()) Text(when {
        loading -> "Leyendo mantenimiento e ITV…"
        error != null -> "No se pudo completar la lectura. Las copias anteriores se conservan."
        emptyVerified -> "El expediente consultado no contiene todavía intervenciones ni inspecciones para este vehículo."
        else -> "No hay una copia del mantenimiento disponible en este móvil. Actualiza cuando tengas conexión."
    })
    rows.forEach { row ->
        val entry = row.entry
        ElevatedCard(Modifier.fillMaxWidth().padding(vertical = 8.dp), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(entry.date.ifBlank { "Fecha pendiente" } + " · " + (entry.kilometers?.let { "${historyNumber(it.toDouble(), 0)} km" } ?: "Km no acreditados"), style = MaterialTheme.typography.titleSmall)
                Text(entry.title, style = MaterialTheme.typography.titleMedium)
                entry.totalCents?.let { Text(historyMoney(it) + if (entry.countedInTotal) "" else " · No se suma al total") }
                row.attachments.forEachIndexed { index, attachment ->
                    OutlinedButton(onClick = { open(attachment.first, false) }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(if (row.attachments.size == 1) "Abrir factura o foto original" else "Abrir original ${index+1}")
                    }
                }
                if (row.attachments.isEmpty()) Text("Original no guardado; actualiza el expediente con conexión.")
                entry.work.forEach { Text("• $it") }
                if (entry.notes.isNotEmpty()) Disclosure("Detalles del documento") {
                    entry.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

private fun historyMoney(cents: Long) = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("es-ES")).format(BigDecimal.valueOf(cents, 2))
private fun historyNumber(value: Double, decimals: Int) = NumberFormat.getNumberInstance(Locale.forLanguageTag("es-ES")).apply { minimumFractionDigits=decimals; maximumFractionDigits=decimals }.format(value)
private fun historyDate(value: String): String = runCatching {
    val formatter=DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm", Locale.forLanguageTag("es-ES"))
    if (value.endsWith("Z") || value.contains('+')) formatter.withZone(ZoneId.systemDefault()).format(Instant.parse(value))
    else formatter.format(LocalDateTime.parse(value))
}.getOrElse { value }
