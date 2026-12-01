package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.RoutePoint
import kotlin.math.cos
import kotlin.math.min

@Composable fun RouteChart(points: List<RoutePoint>, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outline.copy(alpha = .13f)
    val validPoints = points.filter { it.latitude.isFinite() && it.longitude.isFinite() && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 }
    Box(modifier.fillMaxWidth().height(190.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(24.dp))
        .semantics { contentDescription = "Traza GPS local, ${validPoints.size} posiciones. Norte hacia arriba." }) {
        Canvas(Modifier.fillMaxSize().padding(22.dp)) {
            for (i in 0..6) drawLine(grid, Offset(size.width * i / 6, 0f), Offset(size.width * i / 6, size.height), 1f)
            for (i in 0..4) drawLine(grid, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4), 1f)
            if (validPoints.size > 1) {
                val minLat = validPoints.minOf { it.latitude }; val maxLat = validPoints.maxOf { it.latitude }
                val minLon = validPoints.minOf { it.longitude }; val maxLon = validPoints.maxOf { it.longitude }
                val centerLat = (minLat + maxLat) / 2
                val centerLon = (minLon + maxLon) / 2
                val longitudeScale = cos(Math.toRadians(centerLat)).coerceAtLeast(.00001)
                val latRange = (maxLat - minLat).coerceAtLeast(.0001)
                val lonRange = ((maxLon - minLon) * longitudeScale).coerceAtLeast(.0001)
                // One scale for both axes preserves the shape of a local route.
                val scale = min(size.width / lonRange, size.height / latRange)
                fun project(point: RoutePoint) = Offset(
                    (size.width / 2 + (point.longitude - centerLon) * longitudeScale * scale).toFloat(),
                    (size.height / 2 - (point.latitude - centerLat) * scale).toFloat())
                val path = Path()
                validPoints.forEachIndexed { i, p ->
                    val projected = project(p)
                    if (i == 0) path.moveTo(projected.x, projected.y) else path.lineTo(projected.x, projected.y)
                }
                drawPath(path, accent.copy(alpha = .12f), style = Stroke(17f))
                drawPath(path, accent, style = Stroke(5f))
                drawCircle(accent.copy(alpha = .5f), 5f, project(validPoints.first()))
                drawCircle(accent, 8f, project(validPoints.last()))
            }
        }
        if (validPoints.size < 2) Text("Sin recorrido GPS suficiente", modifier = Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text("TRAZA GPS", modifier = Modifier.align(Alignment.BottomStart).padding(14.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("N ↑", modifier = Modifier.align(Alignment.TopEnd).padding(14.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable fun FuelChart(values: List<Float>) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(64.dp).padding(vertical = 8.dp)) {
        if (values.size > 1) {
            val max = (values.maxOrNull() ?: 1f).coerceAtLeast(1f)
            val path = Path()
            values.forEachIndexed { i, v ->
                val x = size.width * i / (values.size - 1)
                val y = size.height - size.height * v / max
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, accent, style = Stroke(3f))
        }
    }
}
