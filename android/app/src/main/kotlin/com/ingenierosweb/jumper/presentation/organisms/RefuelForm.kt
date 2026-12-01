package com.ingenierosweb.jumper.presentation.organisms

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.AppOperation
import com.ingenierosweb.jumper.application.RefuelEligibility
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant

@Composable internal fun RefuelForm(state: AppState, onStop: () -> Unit,
    onAddRefuel: (Double, Double, Boolean, Double?, Boolean) -> Unit) {
    var odometer by rememberSaveable { mutableStateOf("") }
    var manualOdometer by rememberSaveable { mutableStateOf(false) }
    var liters by rememberSaveable { mutableStateOf("") }
    var price by rememberSaveable { mutableStateOf("") }
    var full by rememberSaveable { mutableStateOf(true) }
    var now by remember { mutableStateOf(Instant.now()) }
    var elapsedMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) { now = Instant.now(); elapsedMs = SystemClock.elapsedRealtime(); delay(1000) }
    }
    val readingAge = state.vehicleOdometerUtc?.let { utc ->
        runCatching { Duration.between(Instant.parse(utc), now).seconds }.getOrNull()?.takeIf { it >= 0 }
    }
    val recentOdometer = state.vehicleOdometerKm?.takeIf { readingAge != null && readingAge <= 600 }
    val last = state.refuels.lastOrNull()
    var previousEntryId by rememberSaveable { mutableStateOf(last?.id) }
    LaunchedEffect(last?.id) {
        if (previousEntryId != last?.id) {
            odometer = recentOdometer?.toString().orEmpty(); manualOdometer = false
            liters = ""; price = ""; full = true; previousEntryId = last?.id
        }
    }
    LaunchedEffect(recentOdometer, state.vehicleOdometerUtc) {
        if (!manualOdometer && recentOdometer != null) odometer = recentOdometer.toString()
    }
    val distance = decimalInput(odometer)
    val volume = decimalInput(liters)
    val unitPrice = decimalInput(price)
    val refuelBusy = state.operations.any { it == AppOperation.REFUEL_SAVE || it == AppOperation.REFUEL_DELETE }
    val canAdd = !refuelBusy && (!state.recording || RefuelEligibility.stationary(state, elapsedMs))
    val useVehicleOdometer = !manualOdometer && recentOdometer != null && distance == recentOdometer
    val odometerError = when {
        odometer.isBlank() -> null
        distance == null || distance < 0 -> "Introduce una lectura de odómetro válida."
        last != null && distance < last.odometerKm -> "No puede ser inferior a los ${number(last.odometerKm)} km del último repostaje."
        !manualOdometer && recentOdometer == null -> "Comprueba el cuadro e introduce el odómetro a mano: la lectura guardada ya no es reciente."
        else -> null
    }
    val litersError = if (liters.isNotBlank() && (volume == null || volume <= 0)) "Introduce los litros del surtidor." else null
    val priceError = if (price.isNotBlank() && (unitPrice == null || unitPrice <= 0 || volume?.let { !(it * unitPrice).isFinite() } == true))
        "Introduce un precio por litro válido o déjalo vacío." else null
    Text("Añadir repostaje", style = MaterialTheme.typography.titleLarge)
    Text("El primer depósito lleno marca el inicio. El siguiente lleno cierra el periodo, sumando también los repostajes parciales intermedios.",
        Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (state.recording) {
        StatusLabel(if (canAdd) "Vehículo detenido · puedes guardar sin terminar el viaje" else "Detén el vehículo o finaliza el viaje para guardar", Modifier.padding(bottom = 12.dp))
        AsyncActionButton("Finalizar y guardar viaje", "Guardando viaje…", AppOperation.STOP_TRIP in state.operations, onStop, Modifier.fillMaxWidth())
    }
    OutlinedTextField(odometer, { odometer = it.take(18); manualOdometer = true }, modifier = Modifier.fillMaxWidth(), enabled = canAdd,
        label = { Text("Odómetro del vehículo (km)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true, isError = odometerError != null,
        supportingText = { Text(odometerError ?: if (useVehicleOdometer) "ECU del motor · ${ageLabel(readingAge)}. Puede diferir del cuadro. Puedes corregirlo a mano."
            else "Lectura manual: comprueba los kilómetros totales del cuadro.") })
    if (state.vehicleOdometerKm != null && !useVehicleOdometer) {
        Text("Última lectura de la ECU del motor: ${number(state.vehicleOdometerKm)} km · ${ageLabel(readingAge)}. Puede diferir del cuadro.",
            Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (recentOdometer != null) TextButton(onClick = { odometer = recentOdometer.toString(); manualOdometer = false }, enabled = canAdd) {
            Text("Usar lectura de la ECU")
        }
    }
    Text("Usa siempre la misma referencia para comparar repostajes. Antes de cambiar entre la ECU del motor y el cuadro, comprueba que sus kilómetros coinciden.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(liters, { liters = it.take(18) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), enabled = canAdd,
        label = { Text("Litros añadidos") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true, isError = litersError != null,
        supportingText = { Text(litersError ?: "Usa los litros indicados en el surtidor o recibo.") })
    OutlinedTextField(price, { price = it.take(18) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), enabled = canAdd,
        label = { Text("Precio por litro (€/l, opcional)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true, isError = priceError != null,
        supportingText = { Text(priceError ?: "Sin precio, este repostaje no suma al gasto registrado.") })
    if (volume != null && volume > 0 && unitPrice != null && unitPrice > 0 && priceError == null)
        InfoLine("Importe calculado", "${number(volume * unitPrice, 2)} €")
    RefuelChoice("Depósito lleno", full, canAdd) { full = true }
    RefuelChoice("Repostaje parcial", !full, canAdd) { full = false }
    AsyncActionButton("Guardar repostaje", "Guardando repostaje…", AppOperation.REFUEL_SAVE in state.operations, onClick = { if (distance != null && volume != null) onAddRefuel(distance, volume, full, unitPrice, useVehicleOdometer) },
        enabled = canAdd && distance != null && distance >= 0 && volume != null && volume > 0 && odometerError == null && priceError == null,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
    Text("Guarda únicamente repostajes reales. Al guardar durante un viaje, la observación de consumo puede llevar hasta cinco segundos de retraso.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun decimalInput(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
private fun ageLabel(seconds: Long?): String = when {
    seconds == null -> "fecha no disponible"
    seconds < 60 -> "hace menos de 1 min"
    seconds < 3600 -> "hace ${seconds / 60} min"
    seconds < 86400 -> "hace ${seconds / 3600} h"
    else -> "hace ${seconds / 86400} días"
}
