package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import com.ingenierosweb.jumper.application.AppState
import android.os.SystemClock
import androidx.compose.ui.Alignment
import com.ingenierosweb.jumper.domain.observedFuelLiters
import com.ingenierosweb.jumper.domain.fuelCoveragePercent
import com.ingenierosweb.jumper.domain.instantaneousConsumption
import com.ingenierosweb.jumper.domain.averageConsumption
import com.ingenierosweb.jumper.domain.calibratedFuel
import com.ingenierosweb.jumper.domain.TripTimingSnapshot
import kotlinx.coroutines.delay

@Composable internal fun DrivingReadouts(state: AppState, resetConsumptionSegment: () -> Unit) {
    val clockTick by produceState(SystemClock.elapsedRealtime()) {
        while (true) { value = SystemClock.elapsedRealtime(); delay(1_000) }
    }
    val now = maxOf(clockTick, SystemClock.elapsedRealtime())
    fun reading(key: String) = state.readings[key]?.takeIf { now - it.elapsedMs in 0..15_000 }?.value
    val gpsRecent = state.gpsElapsedMs > 0 && now - state.gpsElapsedMs in 0..10_000
    val gps = state.gpsSpeed?.takeIf { gpsRecent }
    val fuel = reading("fuel")
    val instant = instantaneousConsumption(fuel, gps)
    val coverage = fuelCoveragePercent(state.fuelCoveredSeconds, state.durationSeconds)
    val recordedFuel = observedFuelLiters(state.liters, state.fuelCoveredSeconds)
    val duration = state.tripTiming.run { movingSeconds + idleSeconds + stoppedSeconds + unknownSeconds }
        .coerceAtLeast(state.durationSeconds.toDouble())
    val distance = com.ingenierosweb.jumper.domain.DistanceForConsumption.pick(state.ecuDistance, state.distanceKm,
        state.terrain.distanceCoveredSeconds, duration)
    val average = distance?.let { averageConsumption(state.liters, it.distanceKm, coverage) }
    val factor = state.appliedFuelFactor?.takeIf { it.isFinite() && it > 0 }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("VELOCIDAD GPS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(number(gps, 0), style = MaterialTheme.typography.displayLarge)
        Text("km/h", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Centralita ${number(reading("speed"), 0)} km/h", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
        Text(if (gps == null) "Esperando velocidad GPS reciente" else "GPS ±${number(state.gpsAccuracy?.toDouble(), 0)} m · ${state.satellitesUsed ?: "—"} satélites",
            Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(18.dp))
    ConsumptionSegmentPanel(state.consumptionSegment, state.recording, resetConsumptionSegment, compact = true)
    Spacer(Modifier.height(12.dp))
    MetricPair(if (factor != null) "Consumo ajustado" else "Consumo registrado",
        number(calibratedFuel(instant ?: fuel, factor)), if (instant != null) "l/100 km" else "l/h",
        if (factor != null) "Media ajustada" else "Media estimada", number(calibratedFuel(average, factor)), "l/100 km")
    if (factor != null) {
        InfoLine("ECU original", "${number(instant ?: fuel)} ${if (instant != null) "l/100 km" else "l/h"} · ${number(recordedFuel, 2)} l")
        Text("Ajuste × ${number(factor, 3)} fijado al iniciar este viaje.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else Text("Sin ajuste aplicado a este viaje.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("${number(calibratedFuel(recordedFuel, factor), 2)} l ${if (factor != null) "ajustados" else "registrados"} · cobertura de combustible ${number(coverage, 0)} %" +
        if (average == null) " · media pendiente de distancia y cobertura ≥80 %" else "",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    MetricPair("Distancia GPS", number(state.distanceKm), "km", "Tiempo de registro", elapsedLabel(state.durationSeconds), "")
    InfoLine("Distancia por velocidad del coche", "${number(state.ecuDistance.distanceKm)} km")
    Text(if (distance == null) "Media pendiente: falta cobertura suficiente de distancia. Los túneles no se rellenan con una línea recta."
        else "Distancia para la media: ${if (distance.source == "ECU") "velocidad del coche" else "GPS"}. Las dos distancias se conservan por separado.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TripTimingReadouts(state.tripTiming)
    if (state.recording && !state.identityConfirmed) Text("Enlace del vehículo sin confirmar. El GPS sigue registrando; el consumo queda pendiente de nuevas señales.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    Text("El registro incluye paradas y esperas de reconexión. Los intervalos sin señales no se cuentan como conducción ni consumo.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = .2f))
    MetricPair("Refrigerante", number(reading("coolant"), 0), "°C", "Motor", number(reading("rpm"), 0), "rpm")
    TerrainReadouts(state.terrain, stale = !gpsRecent)
    val hasInjection = state.readings.containsKey("fuel_injection") || state.injectionCoveredSeconds > 0
    InjectionEstimate(observedFuelLiters(state.injectionLiters, state.injectionCoveredSeconds),
        fuelCoveragePercent(state.injectionCoveredSeconds, state.durationSeconds).takeIf { hasInjection },
        reading("fuel_injection"), live = true)
}

@Composable internal fun TripTimingReadouts(timing: TripTimingSnapshot?) {
    if (timing == null) {
        InfoLine("Tiempos de conducción", "Sin registro")
        return
    }
    MetricPair("En movimiento", elapsedLabel(timing.movingSeconds.toLong()), "",
        "Ralentí", elapsedLabel(timing.idleSeconds.toLong()), "")
    InfoLine("Parado", elapsedLabel(timing.stoppedSeconds.toLong()))
    if (timing.unknownSeconds > 0) {
        InfoLine("Sin datos suficientes", elapsedLabel(timing.unknownSeconds.toLong()))
    }
}
