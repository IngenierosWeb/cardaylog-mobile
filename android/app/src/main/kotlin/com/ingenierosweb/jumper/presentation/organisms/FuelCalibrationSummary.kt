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
import androidx.compose.runtime.saveable.rememberSaveable
import com.ingenierosweb.jumper.domain.CalibrationStatus
import com.ingenierosweb.jumper.domain.FuelCostSummary
import com.ingenierosweb.jumper.domain.HeaterFuelSupply

@Composable internal fun FuelCalibrationSummary(calibration: CalibrationStatus, costs: FuelCostSummary) {
    val supplyUnknown = calibration.auxiliaryConsumerPresent && calibration.heaterFuelSupply == HeaterFuelSupply.UNKNOWN
    Text("Consumo total del depósito", style = MaterialTheme.typography.titleLarge)
    Text(if (supplyUnknown)
        "La alimentación de la calefacción está sin confirmar. La media entre llenados describe el depósito, sin atribuir su consumo a la calefacción."
        else if (calibration.auxiliaryConsumerPresent)
        "Los litros entre llenados incluyen el motor y la calefacción. Esta media describe el depósito completo."
        else "Los litros del surtidor y los kilómetros de tu odómetro son la referencia.",
        Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    MetricPair("Medido en surtidor", number(calibration.realL100Km), "l/100 km",
        "Ajuste para nuevos viajes", if (calibration.auxiliaryConsumerPresent) "En pausa" else calibration.factor?.let { "× ${number(it, 3)}" } ?: "Sin ajuste", "")
    if (calibration.periodKm != null && calibration.periodLiters != null) {
        Text("Último periodo cerrado: ${number(calibration.periodKm)} km · ${number(calibration.periodLiters, 2)} l",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (calibration.auxiliaryConsumerPresent) Text(
        if (supplyUnknown) "Ajuste del motor en pausa: confirma de qué depósito toma combustible la calefacción. Los consumos originales del motor se conservan."
        else "Ajuste del motor en pausa: no podemos separar lo que gastó la calefacción. Los consumos originales del motor se conservan.",
        Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
    else InfoLine("Periodos válidos para ajustar", calibration.validPeriods.toString())
    Text(calibration.message, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
    InfoLine("Cobertura de consumo grabado", calibration.recordingCoveragePercent?.let { "${number(it, 0)} %" } ?: "Sin periodo")
    InfoLine("Distancia GPS / odómetro", calibration.distanceCoveragePercent?.let { "${number(it, 0)} %" } ?: "Sin periodo")
    if (calibration.distanceCoveragePercent != null) Text("100 % significa que las distancias coinciden. Puede superar el 100 % si el GPS suma más kilómetros. Ambos porcentajes corresponden al último periodo entre llenados.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(if (calibration.auxiliaryConsumerPresent)
        "Los viajes ya grabados conservan su factor. Los nuevos usan el consumo original del motor."
        else "El ajuste se fija al iniciar cada viaje. Los litros originales del motor se conservan y los viajes anteriores mantienen su factor.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(20.dp))
    Text("Gasto en combustible", style = MaterialTheme.typography.titleLarge)
    MetricPair("Compras con precio", if (costs.pricedRefuels > 0) number(costs.recordedCostEur, 2) else "—", "€ registrados",
        "Coste total del depósito", number(costs.lastPeriodEurPer100Km, 2), "€/100 km")
    Text("Precio guardado en ${costs.pricedRefuels} de ${costs.totalRefuels} repostajes. El gasto incluye el combustible comprado para este depósito. Las compras sin precio no se incluyen; no se estiman precios antiguos.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (costs.lastPeriodRefuels > 0) Text(
        if (costs.lastPeriodEurPer100Km != null) "Coste del último periodo cerrado: ${number(costs.lastPeriodCostEur, 2)} € en ${number(costs.lastPeriodKm)} km. Excluye el llenado inicial."
        else "Coste por distancia pendiente: el último periodo necesita kilómetros y precio en sus ${costs.lastPeriodRefuels} repostajes (${costs.lastPeriodPricedRefuels} con precio).",
        Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    CalibrationExplanation(calibration.auxiliaryConsumerPresent, supplyUnknown)
}

@Composable private fun CalibrationExplanation(auxiliaryConsumerPresent: Boolean, supplyUnknown: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(if (expanded) "Ocultar cómo se calcula" else "Cómo se calcula el ajuste")
        Spacer(Modifier.width(6.dp)); Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
    }
    if (expanded && supplyUnknown) {
        Text("No está confirmado si la calefacción utiliza este depósito o uno independiente. Hasta confirmarlo, los litros del surtidor no se usan para ajustar el consumo del motor. Se conserva la media total del depósito.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else if (expanded && auxiliaryConsumerPresent) {
        Text("La calefacción toma gasoil del mismo depósito y puede gastarlo con cero kilómetros. Por eso los litros del surtidor no se usan para corregir las lecturas del motor. Se guardan el consumo total del depósito, los gastos y las bajadas orientativas en parado por separado.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Los viajes anteriores conservan el factor que tenían al grabarse.", Modifier.padding(top = 10.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else if (expanded) {
        Text("Cada periodo válido aporta al ajuste según los litros registrados por el motor. Se necesitan al menos 50 km y 5 litros del surtidor, lecturas de combustible durante al menos el 90 % del tiempo de los viajes grabados y que la distancia GPS coincida con el odómetro dentro de un 10 %.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Solo se aceptan factores entre 0,5 y 2. Sin registro suficiente, el consumo medido entre llenados sigue siendo útil, aunque no ajuste el motor.",
            Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
