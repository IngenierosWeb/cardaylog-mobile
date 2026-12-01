package com.ingenierosweb.jumper.presentation.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import com.ingenierosweb.jumper.presentation.organisms.*
import androidx.compose.ui.text.font.FontWeight
import com.ingenierosweb.jumper.application.TripDetails
import com.ingenierosweb.jumper.domain.averageConsumption
import com.ingenierosweb.jumper.domain.calibratedFuel
import com.ingenierosweb.jumper.presentation.HistoryActions

@Composable internal fun TripDetailsScreen(trip: TripDetails, actions: HistoryActions, exporting: Boolean = false) {
    TextButton(actions.closeTrip, Modifier.heightIn(min = 48.dp)) { Icon(Icons.Outlined.ArrowBack, null); Spacer(Modifier.width(8.dp)); Text("Todos los viajes") }
    Text(localDateLabel(trip.started), style = MaterialTheme.typography.titleLarge)
    if (trip.demo) {
        Text("No hay un viaje real seleccionado.")
        return
    }
    if (!trip.complete || trip.interrupted) Text(if (trip.interrupted) "Registro interrumpido. Se conservan los datos guardados; el tiempo sin señales sigue siendo desconocido." else "Registro sin cerrar. Se muestran los datos que llegaron a guardarse.",
        Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    MetricPair("Distancia GPS", number(trip.distanceKm), "km", "Tiempo de registro", elapsedLabel(trip.durationSeconds), "")
    TripTimingReadouts(trip.tripTiming)
    val duration = trip.tripTiming?.run { movingSeconds + idleSeconds + stoppedSeconds + unknownSeconds }
        ?.coerceAtLeast(trip.durationSeconds.toDouble()) ?: trip.durationSeconds.toDouble()
    val distance = com.ingenierosweb.jumper.domain.DistanceForConsumption.pick(trip.ecuDistance, trip.distanceKm,
        trip.gpsCoveredSeconds, duration)
    val average = distance?.let { averageConsumption(trip.liters, it.distanceKm, trip.coveragePercent) }
    InfoLine("Distancia por velocidad del coche", "${number(trip.ecuDistance.distanceKm)} km")
    Text(if (distance == null) "Media pendiente: distancia con cobertura insuficiente."
        else "Distancia para la media: ${if (distance.source == "ECU") "velocidad del coche" else "GPS"}.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    MetricPair("Combustible registrado", number(trip.liters, 2), "l", "Media estimada",
        number(average), "l/100 km")
    val factor = trip.appliedFuelFactor?.takeIf { it.isFinite() && it > 0 }
    if (factor != null) {
        MetricPair("Estimación ajustada", number(calibratedFuel(trip.liters, factor), 2), "l", "Media ajustada",
            number(calibratedFuel(average, factor)), "l/100 km")
        Text("Factor × ${number(factor, 3)} fijado al iniciar este viaje. Las nuevas calibraciones no lo cambian.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else Text("Este viaje no tiene un factor de ajuste aplicado.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("${trip.samples} lecturas · cobertura de combustible ${number(trip.coveragePercent, 0)} %",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    trip.fuelSources.sorted().forEach { source ->
        val method = com.ingenierosweb.jumper.domain.FuelMethod.entries.firstOrNull { it.name == source.substringAfterLast(':') }
        Text(method?.let { "${it.label} · ECU ${source.split(':').getOrNull(1).orEmpty()}" }
            ?: "Fuente registrada: $source", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text("Los litros corresponden a los intervalos con datos. Los huecos no se rellenan con consumo supuesto.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    InjectionEstimate(trip.injectionLiters, trip.injectionCoveragePercent)
    trip.consumptionSegment?.let {
        Spacer(Modifier.height(20.dp))
        Text("Último tramo guardado", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ConsumptionSegmentPanel(it)
    }
    trip.tankLevel?.let {
        Spacer(Modifier.height(20.dp))
        TankLevelReadouts(it, historical = true)
    }
    Spacer(Modifier.height(18.dp))
    RecordedRouteMap(trip.routeSegments.ifEmpty { trip.route.map { listOf(it) } })
    Spacer(Modifier.height(20.dp))
    TripExplorer(trip.series, trip.id, trip.terrain?.altitudeReference)
    trip.behavior?.let { TripBehaviorPanel(it) }
    TerrainReadouts(trip.terrain)
    trip.terrain?.takeIf { it.distanceCoveredSeconds > 0 }?.let { terrain ->
        InfoLine("Velocidad GPS máxima", "${number(terrain.maxSpeedKmh, 0)} km/h")
        InfoLine("Tiempo con distancia GPS", elapsedLabel(terrain.distanceCoveredSeconds.toLong()))
    }
    if (trip.signals.isNotEmpty()) {
        Text("Estadísticas de señales", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.titleLarge)
        Text("Mínimo · media · máximo, solo muestras registradas.", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        trip.signals.toSortedMap().forEach { (_, signal) ->
            Column(Modifier.padding(vertical = 12.dp)) {
                Text(signal.label, style = MaterialTheme.typography.titleMedium)
                Text("${number(signal.min)} · ${number(signal.average)} · ${number(signal.max)} ${signal.unit}",
                    Modifier.padding(top = 4.dp), fontWeight = FontWeight.Medium)
                Text("${signal.count} muestras", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .16f))
        }
    }
    Spacer(Modifier.height(22.dp))
    AsyncActionButton("Exportar este viaje", "Preparando exportación…", exporting, { actions.exportTrip(trip.id) }, Modifier.fillMaxWidth())
}
