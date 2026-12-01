package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.AppOperation
import com.ingenierosweb.jumper.domain.HeaterFuelSource
import com.ingenierosweb.jumper.domain.HeaterUsageDraft
import com.ingenierosweb.jumper.domain.HeaterUsageEntry
import com.ingenierosweb.jumper.presentation.atoms.number
import com.ingenierosweb.jumper.presentation.molecules.AsyncActionButton

@Composable internal fun HeaterUsageForm(state: AppState, editing: HeaterUsageEntry?, enabled: Boolean,
    onSave: (HeaterUsageDraft) -> Unit, onNew: () -> Unit) {
    val lastPrice = state.refuels.lastOrNull { it.pricePerLiterEur != null }?.pricePerLiterEur
    var travel by rememberSaveable { mutableStateOf(editing?.travel.orEmpty()) }
    var days by rememberSaveable { mutableStateOf(editing?.daysUsed?.toString() ?: "1") }
    var hours by rememberSaveable { mutableStateOf(editing?.hours?.toString().orEmpty()) }
    var liters by rememberSaveable { mutableStateOf(editing?.takeIf { it.source == HeaterFuelSource.MEASURED }?.liters?.toString().orEmpty()) }
    var price by rememberSaveable { mutableStateOf((if (editing != null) editing.pricePerLiterEur else lastPrice)?.toString().orEmpty()) }
    val drop = state.parkedFuel.lastChange?.takeIf { state.tankSettings.sensorTrusted }
    val dropKey = drop?.let { "${it.from.utc}|${it.to.utc}" }
    val preservingDrop = editing?.source == HeaterFuelSource.STATIONARY_DROP
    val alreadyAssigned = dropKey != null && state.heaterEntries.any { it.id != editing?.id && it.parkedDropKey == dropKey }
    var useDrop by rememberSaveable(if (preservingDrop) editing?.parkedDropKey else dropKey) { mutableStateOf(preservingDrop) }
    var confirmed by rememberSaveable(if (preservingDrop) editing?.parkedDropKey else dropKey) { mutableStateOf(preservingDrop) }
    val dayCount = days.trim().toIntOrNull()
    val hourCount = heaterDecimal(hours)
    val measuredLiters = heaterDecimal(liters)
    val unitPrice = heaterDecimal(price)
    val daysError = days.isNotBlank() && (dayCount == null || dayCount !in 1..366)
    val hoursError = hours.isNotBlank() && (hourCount == null || hourCount <= 0 || dayCount?.let { hourCount > it * 24.0 } == true)
    val litersError = liters.isNotBlank() && (measuredLiters == null || measuredLiters <= 0)
    val priceError = price.isNotBlank() && (unitPrice == null || unitPrice <= 0)
    val valid = enabled && travel.isNotBlank() && dayCount != null && dayCount in 1..366 &&
        !hoursError && !litersError && !priceError &&
        (!useDrop || (confirmed && (preservingDrop || (drop != null && !alreadyAssigned))))
    Text(if (editing == null) "Añadir uso de calefacción" else "Editar uso de calefacción", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(travel, { travel = it.take(120) }, enabled = enabled,
        label = { Text("Viaje / lugar") }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), singleLine = true,
        supportingText = { Text("Un mismo nombre agrupa los usos de un viaje de varios días.") })
    HeaterNumberField(days, { days = it.take(3) }, "Días de uso", enabled, daysError,
        if (daysError) "Introduce entre 1 y 366 días." else "Cuenta días en los que usaste la calefacción; no son días completos encendida.", KeyboardType.Number)
    HeaterNumberField(hours, { hours = it.take(18) }, "Horas de uso (opcional)", enabled, hoursError,
        if (hoursError) "Introduce horas positivas que no superen la duración de los días anotados." else "Déjalo vacío si no sabes cuántas horas estuvo encendida.")
    HeaterNumberField(liters, { liters = it.take(18) }, "Litros medidos solo de calefacción (opcional)", enabled && !useDrop, litersError,
        if (litersError) "Introduce litros positivos o deja el campo vacío." else "Solo una medida específica: por ejemplo, reponer lo gastado durante una noche con el motor apagado todo el intervalo.")
    Text("No uses aquí todos los litros de un repostaje si también has conducido. Las estimaciones guardadas no se convierten en medidas al editar.",
        Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    HeaterNumberField(price, { price = it.take(18) }, "Precio por litro (€/l, opcional)", enabled, priceError,
        if (priceError) "Introduce un precio positivo o deja el campo vacío." else "Propuesto desde el último repostaje con precio. Puedes cambiarlo o vaciarlo: vacío significa coste pendiente.")
    if (preservingDrop || drop != null) {
        HeaterCheck(if (preservingDrop) "Conservar bajada asociada" else "Usar última bajada en parado", useDrop,
            enabled && (preservingDrop || !alreadyAssigned)) {
            useDrop = it
            confirmed = false
            if (it) liters = ""
        }
        if (preservingDrop) {
            Text("≈ ${number(editing?.liters, 2)} l · comparación asociada al guardar este registro.", style = MaterialTheme.typography.bodySmall)
            editing?.parkedDropKey?.split('|')?.takeIf { it.size == 2 }?.let {
                Text("${heaterUsageDate(it[0])} → ${heaterUsageDate(it[1])}", style = MaterialTheme.typography.bodySmall)
            }
            Text("Conservar mantiene la comparación original, aunque el aforador esté ahora desactivado. Para asignar otra comparación, elimina este registro y crea uno nuevo.",
                Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
        } else drop?.let { measurement ->
            Text("≈ ${number(measurement.liters, 2)} l · ${heaterUsageDate(measurement.from.utc)} → ${heaterUsageDate(measurement.to.utc)}",
                style = MaterialTheme.typography.bodySmall)
        }
        if (!preservingDrop && alreadyAssigned) Text("Esta comparación ya está asignada a otro uso. No puede contarse dos veces.",
            Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
        if (useDrop) {
            Text("La bajada es orientativa y no demuestra su causa. El motor también consume al ralentí sin recorrer kilómetros.",
                Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
            HeaterCheck("Confirmo que el motor estuvo apagado durante TODO este intervalo y que este uso de calefacción corresponde a la comparación mostrada.",
                confirmed, enabled) { confirmed = it }
        }
    }
    if (preservingDrop && !useDrop) Text("Al guardar sin conservar la bajada, este registro se calculará con los datos del formulario y perderá aquella atribución.",
        Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall)
    Text(if ((editing != null && editing.tripId == null) || (editing == null && (state.sessionId == null || state.demo))) "Se guardará sin sesión de conducción; el viaje/lugar permite agrupar varios trayectos."
        else if (editing != null) "Se conserva la sesión de conducción asociada al registro."
        else "Se asociará también a la sesión actual; el viaje/lugar agrupa el viaje completo.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Sin litros medidos, se estimará solo si anotas horas y existe una referencia propia. De lo contrario, litros y coste quedan pendientes. El precio y la referencia utilizados quedan guardados con cada uso.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    AsyncActionButton(if (editing == null) "Guardar uso de calefacción" else "Guardar cambios", "Guardando calefacción…", AppOperation.HEATER_SAVE in state.operations, onClick = {
        if (valid && dayCount != null) onSave(HeaterUsageDraft(travel = travel, daysUsed = dayCount, hours = hourCount,
            measuredLiters = measuredLiters, pricePerLiterEur = unitPrice, useParkedDrop = useDrop, engineOffConfirmed = confirmed))
    }, enabled = valid, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
    TextButton(onClick = onNew, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(if (editing == null) "Vaciar formulario" else "Cancelar edición")
    }
}

@Composable private fun HeaterNumberField(value: String, onChange: (String) -> Unit, label: String,
    enabled: Boolean, isError: Boolean, hint: String, keyboardType: KeyboardType = KeyboardType.Decimal) {
    OutlinedTextField(value, onChange, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        isError = isError, supportingText = { Text(hint) })
}

@Composable private fun HeaterCheck(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange, enabled = enabled)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

private fun heaterDecimal(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
