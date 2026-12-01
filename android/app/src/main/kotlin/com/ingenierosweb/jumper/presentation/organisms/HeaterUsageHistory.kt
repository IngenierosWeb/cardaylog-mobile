package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.domain.HeaterFuelSource
import com.ingenierosweb.jumper.domain.HeaterUsage
import com.ingenierosweb.jumper.domain.HeaterUsageEntry
import com.ingenierosweb.jumper.domain.HeaterUsageSummary
import com.ingenierosweb.jumper.presentation.atoms.number
import com.ingenierosweb.jumper.presentation.molecules.InfoLine
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable internal fun HeaterUsageReadouts(summary: HeaterUsageSummary, entriesWithHours: Int) {
    InfoLine("Uso anotado", "${summary.daysUsed} días anotados")
    InfoLine("Horas anotadas · suma parcial", if (entriesWithHours > 0) "${number(summary.hours, 1)} h en $entriesWithHours de ${summary.entries} registros" else "Pendientes en todos los registros")
    InfoLine("Litros conocidos · suma parcial", summary.liters?.let { "${number(it, 2)} l" } ?: "Pendientes")
    InfoLine("Coste conocido · suma parcial", summary.costEur?.let { "${number(it, 2)} €" } ?: "Pendiente")
    Text("${summary.measuredEntries} medidos · ${summary.estimatedEntries} estimados/orientativos · ${summary.pendingEntries} con litros pendientes. Coste conocido en ${summary.pricedEntries} de ${summary.entries} registros. Las horas solo suman las anotadas.",
        Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(summary.learnedRateLph?.let { "Referencia propia: ${number(it, 3)} l/h, calculada con litros y horas medidos solo de calefacción." }
        ?: "Sin referencia propia de l/h. Sin medida ni referencia, los litros y el coste quedan pendientes.",
        Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable internal fun HeaterUsageHistory(entries: List<HeaterUsageEntry>, enabled: Boolean,
    onEdit: (HeaterUsageEntry) -> Unit, onDelete: (HeaterUsageEntry) -> Unit) {
    Text("Por viaje / lugar", style = MaterialTheme.typography.titleMedium)
    if (entries.isEmpty()) Text("Todavía no hay usos de calefacción registrados.", Modifier.padding(top = 8.dp))
    entries.groupBy { it.travel }.forEach { (travel, group) ->
        Text(travel, Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleMedium)
        HeaterUsageReadouts(HeaterUsage.summary(group), group.count { it.hours != null })
    }
    if (entries.isNotEmpty()) Text("Historial de usos", Modifier.padding(top = 18.dp), style = MaterialTheme.typography.titleMedium)
    entries.asReversed().forEach { entry ->
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            Text(heaterUsageDate(entry.utc), style = MaterialTheme.typography.labelMedium)
            Text(entry.travel, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)
            Text("${entry.daysUsed} días anotados · ${entry.hours?.let { "${number(it, 1)} h" } ?: "horas sin anotar"}")
            Text(when (entry.source) {
                HeaterFuelSource.UNKNOWN -> "Litros pendientes · coste pendiente"
                HeaterFuelSource.MEASURED -> "Medido solo de calefacción · ${number(entry.liters, 2)} l"
                HeaterFuelSource.ESTIMATED -> "Estimado con referencia propia · ≈ ${number(entry.liters, 2)} l"
                HeaterFuelSource.STATIONARY_DROP -> "Bajada de depósito asignada · orientativa · ≈ ${number(entry.liters, 2)} l"
            }, Modifier.padding(top = 4.dp))
            Text(entry.costEur?.let { "${number(it, 2)} € · ${number(entry.pricePerLiterEur, 3)} €/l guardados" }
                ?: "Coste pendiente${if (entry.pricePerLiterEur == null) " · precio sin anotar" else " · litros pendientes"}",
                Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
            entry.referenceRateLph?.let { Text("Referencia guardada: ${number(it, 3)} l/h", style = MaterialTheme.typography.bodySmall) }
            Text(if (entry.tripId == null) "Sin sesión de conducción asociada" else "Vinculado a una sesión de conducción",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onEdit(entry) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Editar") }
                TextButton(onClick = { onDelete(entry) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Eliminar") }
            }
        }
        HorizontalDivider()
    }
}

internal fun heaterUsageDate(utc: String): String = runCatching {
    DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm", Locale.forLanguageTag("es-ES"))
        .withZone(ZoneId.systemDefault()).format(Instant.parse(utc))
}.getOrElse { utc }
