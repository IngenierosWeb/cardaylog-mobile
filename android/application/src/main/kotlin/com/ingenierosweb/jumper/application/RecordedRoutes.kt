package com.ingenierosweb.jumper.application

import kotlin.math.*

data class RecordedRoute(val sessionId: String, val segments: List<List<RoutePoint>>)
data class RouteHistory(val vehicleId: String, val routes: List<RecordedRoute>) {
    val pointCount: Int get() = routes.sumOf { route -> route.segments.sumOf { it.size } }
}
data class GpsRouteSample(val elapsedMs: Long, val latitude: Double, val longitude: Double, val accuracyM: Double?, val mock: Boolean = false)

object RecordedRoutes {
    fun segment(samples: Sequence<GpsRouteSample>, maxPointsPerSegment: Int = 4000): List<List<RoutePoint>> {
        require(maxPointsPerSegment >= 2)
        val segments = mutableListOf<MutableList<RoutePoint>>()
        var previous: GpsRouteSample? = null
        samples.forEach { sample ->
            if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
            val valid = sample.elapsedMs >= 0 && sample.latitude.isFinite() && sample.longitude.isFinite() &&
                sample.latitude in -85.05112878..85.05112878 && sample.longitude in -180.0..180.0 &&
                sample.accuracyM?.let { it.isFinite() && it in 0.0..50.0 } == true && !sample.mock
            if (!valid) { previous = null; return@forEach }
            val before = previous
            val seconds = before?.let { (sample.elapsedMs - it.elapsedMs) / 1000.0 }
            // A new segment preserves unknown gaps, reboot clocks and physically implausible jumps.
            if (before == null || seconds == null || seconds <= 0 || seconds > 30 || distance(before, sample) > seconds * (250.0 / 3.6) + 100) {
                segments += mutableListOf<RoutePoint>()
            }
            segments.last() += RoutePoint(sample.latitude, sample.longitude)
            previous = sample
        }
        return segments.map { points ->
            if (points.size <= maxPointsPerSegment) points else simplify(points)
        }
    }
    // Keep bends within 8 m; a complex road may retain more points than the simplification threshold.
    private fun simplify(points: List<RoutePoint>): List<RoutePoint> {
        val keep = BooleanArray(points.size)
        keep[0] = true; keep[points.lastIndex] = true
        val pending = java.util.ArrayDeque<Pair<Int, Int>>()
        pending.add(0 to points.lastIndex)
        while (pending.isNotEmpty()) {
            if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
            val (start, end) = pending.removeLast()
            var furthest = -1; var maxDistance = 8.0
            val a = points[start]; val b = points[end]
            val longitudeScale = cos(Math.toRadians((a.latitude + b.latitude) / 2)) * 111320
            val bx = (b.longitude - a.longitude) * longitudeScale
            val by = (b.latitude - a.latitude) * 111320
            val squared = bx * bx + by * by
            for (i in start + 1 until end) {
                val x = (points[i].longitude - a.longitude) * longitudeScale
                val y = (points[i].latitude - a.latitude) * 111320
                val fraction = if (squared == 0.0) 0.0 else ((x * bx + y * by) / squared).coerceIn(0.0, 1.0)
                val distance = hypot(x - fraction * bx, y - fraction * by)
                if (distance > maxDistance) { maxDistance = distance; furthest = i }
            }
            if (furthest >= 0) { keep[furthest] = true; pending.add(start to furthest); pending.add(furthest to end) }
        }
        return points.filterIndexed { index, _ -> keep[index] }
    }
    fun segment(samples: List<GpsRouteSample>, maxPointsPerSegment: Int = 4000) = segment(samples.asSequence(), maxPointsPerSegment)
    private fun distance(a: GpsRouteSample, b: GpsRouteSample): Double {
        val lat = Math.toRadians(b.latitude - a.latitude)
        val lon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(lat / 2).pow(2) + cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(lon / 2).pow(2)
        return 6371000 * 2 * asin(sqrt(h.coerceIn(0.0,1.0)))
    }
}
