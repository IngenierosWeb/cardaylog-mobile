package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.TripChartPoint
import com.ingenierosweb.jumper.presentation.atoms.number
import com.ingenierosweb.jumper.presentation.atoms.elapsedLabel
import kotlin.math.abs

/** All four panels share a time axis and one inspectable instant. Nulls break the line. */
@Composable fun TripExplorer(series: List<TripChartPoint>, identity: String, altitudeReference: String? = null) {
    val points = remember(series) { series.filter { it.seconds.isFinite() && it.seconds >= 0 }.sortedBy { it.seconds } }
    var selection by remember(identity) { mutableStateOf<Double?>(null) }
    Text("Explora el viaje", style = MaterialTheme.typography.titleLarge)
    if (points.isEmpty()) {
        Text("Las gráficas aparecerán al registrar lecturas. Los tramos sin datos se mostrarán como huecos.",
            Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val first = points.first().seconds
    val last = points.last().seconds
    val gapLimit = remember(points) {
        val intervals = points.zipWithNext { a, b -> b.seconds - a.seconds }
            .filter { it.isFinite() && it > 0 }.sorted()
        maxOf(15.0, (intervals.getOrNull(intervals.size / 2) ?: 5.0) * 2.5)
    }
    val requested = (selection ?: last).coerceIn(first, last)
    val sample = points.minByOrNull { abs(it.seconds - requested) }!!
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Instante ${elapsedLabel(sample.seconds.toLong())}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { selection = null }, Modifier.heightIn(min = 48.dp)) { Text("Ir al final") }
    }
    Text("Toca una gráfica o desliza para comparar las señales en el mismo instante.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (last > first) {
        Slider(value = requested.toFloat(), onValueChange = { selection = it.toDouble() },
            valueRange = first.toFloat()..last.toFloat(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics { contentDescription = "Instante del viaje, ${elapsedLabel(sample.seconds.toLong())}" })
    }
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val select: (Double) -> Unit = { selection = it }
    TimelinePanel("Velocidad", "km/h", points, sample.seconds, primary, { it.gpsSpeedKmh },
        "GPS ${number(sample.gpsSpeedKmh, 0)} · ECU ${number(sample.ecuSpeedKmh, 0)} km/h",
        secondary, { it.ecuSpeedKmh }, fromZero = true, gapLimit = gapLimit, onSelect = select)
    TimelinePanel("Consumo", "l/h", points, sample.seconds, primary, { it.fuelLph },
        "${number(sample.fuelLph)} l/h", fromZero = true, gapLimit = gapLimit, onSelect = select)
    TimelinePanel("Refrigerante", "°C", points, sample.seconds, primary, { it.coolantC },
        "${number(sample.coolantC, 0)} °C", gapLimit = gapLimit, onSelect = select)
    TimelinePanel("Altitud", "m", points, sample.seconds, primary, { it.altitudeM },
        "${number(sample.altitudeM, 0)} m", emptyLabel = "Sin altitud registrada", gapLimit = gapLimit, onSelect = select)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(elapsedLabel(first.toLong()), style = MaterialTheme.typography.labelSmall)
        Text(elapsedLabel(last.toLong()), style = MaterialTheme.typography.labelSmall)
    }
    Text("Velocidad: GPS en línea continua, ECU en línea discontinua. Huecos = sin muestra válida. Consumo en l/h para comparar también las paradas.",
        Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (points.any { it.altitudeM != null }) Text("Referencia de la última posición: ${altitudeReference ?: "no disponible"}.",
        Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable private fun TimelinePanel(
    title: String, unit: String, points: List<TripChartPoint>, selected: Double,
    color: Color, value: (TripChartPoint) -> Double?, inspection: String,
    secondColor: Color = color, secondValue: ((TripChartPoint) -> Double?)? = null,
    fromZero: Boolean = false, emptyLabel: String = "Sin datos registrados", gapLimit: Double,
    onSelect: (Double) -> Unit
) {
    val values = remember(points, title) {
        points.flatMap { p -> listOfNotNull(value(p), secondValue?.invoke(p)) }.filter { it.isFinite() }
    }
    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(inspection, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (values.isEmpty()) {
            Text(emptyLabel, Modifier.padding(vertical = 18.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val low = if (fromZero) 0.0 else values.min()
            val high = values.max().coerceAtLeast(low + 1.0)
            val start = points.first().seconds
            val span = (points.last().seconds - start).coerceAtLeast(1.0)
            val grid = MaterialTheme.colorScheme.outline.copy(alpha = .22f)
            val cursor = MaterialTheme.colorScheme.onSurface
            Text("Escala ${number(low, 0)} a ${number(high, 0)} $unit", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Canvas(Modifier.fillMaxWidth().height(88.dp).padding(vertical = 6.dp)
                .semantics { contentDescription = "$title. $inspection. Rango ${number(low)} a ${number(high)} $unit" }
                .pointerInput(start, span) { detectTapGestures { onSelect(start + (it.x / size.width).coerceIn(0f, 1f) * span) } }) {
                for (i in 0..2) drawLine(grid, Offset(0f, size.height * i / 2), Offset(size.width, size.height * i / 2), 1f)
                fun position(p: TripChartPoint, v: Double) = Offset(
                    ((p.seconds - start) / span * size.width).toFloat(),
                    (size.height * (1 - (v - low) / (high - low))).toFloat())
                fun line(get: (TripChartPoint) -> Double?, tint: Color, dashed: Boolean) {
                    val path = Path()
                    var previous: TripChartPoint? = null
                    points.forEach { point ->
                        val v = get(point)?.takeIf { it.isFinite() }
                        if (v == null) previous = null else {
                            val p = position(point, v)
                            // Long sampling gaps never imply a measured transition.
                            if (previous == null || point.seconds - previous!!.seconds > gapLimit) path.moveTo(p.x, p.y)
                            else path.lineTo(p.x, p.y)
                            previous = point
                        }
                    }
                    drawPath(path, tint, style = Stroke(2.dp.toPx(), pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(9.dp.toPx(), 5.dp.toPx())) else null))
                    points.minByOrNull { abs(it.seconds - selected) }?.let { point ->
                        get(point)?.takeIf { it.isFinite() }?.let { drawCircle(tint, 4.dp.toPx(), position(point, it)) }
                    }
                }
                val x = ((selected - start) / span * size.width).toFloat()
                drawLine(cursor.copy(alpha = .5f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                line(value, color, false)
                secondValue?.let { line(it, secondColor, true) }
            }
        }
    }
}
