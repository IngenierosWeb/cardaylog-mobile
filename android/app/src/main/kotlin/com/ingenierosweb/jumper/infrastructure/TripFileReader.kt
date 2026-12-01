package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.domain.*
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.TreeMap

internal class LimitedInput(input: InputStream, private var remaining: Long) : FilterInputStream(input) {
    override fun read(): Int = if (remaining <= 0) -1 else super.read().also { if (it >= 0) remaining-- }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (remaining <= 0) return -1
        return super.read(bytes, offset, minOf(length.toLong(), remaining).toInt()).also { if (it > 0) remaining -= it }
    }
}
internal fun csvRows(file: File, length: Long = file.length(), consume: (Map<String, String>) -> Unit) {
    LimitedInput(file.inputStream(), length).bufferedReader().use { reader ->
        val header = CsvCodec.parse(reader.readLine() ?: return)
        reader.forEachLine { line ->
            val cells = CsvCodec.parse(line)
            if (cells.size == header.size) consume(header.zip(cells).toMap())
        }
    }
}
internal fun Map<String, String>.number(key: String): Double? = get(key)?.toDoubleOrNull()?.takeIf { it.isFinite() }

internal class TripFileReader {
    private data class Range(var min: Double, var max: Double, var sum: Double, var count: Int, val unit: String)
    fun read(directory: File, meta: JSONObject, lengths: Map<String, Long>): TripDetails {
        val buckets = TreeMap<Long, MutableMap<String, Double>>()
        val ranges = mutableMapOf<String, Range>()
        val behavior = TripBehaviorAccumulator()
        val fuelSources = mutableSetOf<String>()
        val speedDistance = SpeedDistanceTracker()
        val gpsSamples = mutableListOf<GpsSample>()
        var firstMs = Long.MAX_VALUE
        var lastMs = 0L
        var readings = 0L
        fun bucket(ms: Long) = buckets.getOrPut(ms / 5000) { mutableMapOf() }
        val telemetry = File(directory, "telemetry.csv")
        if (telemetry.exists()) csvRows(telemetry, lengths[telemetry.name] ?: 0) { row ->
            val ms = row.number("elapsed_ms")?.toLong()
            val value = row.number("value")
            val key = row["key"]
            if (ms != null && value != null && key != null) {
                if (key == "fuel") row["source"]?.takeIf { it.isNotBlank() }?.let(fuelSources::add)
                behavior.add(Reading(key, value, row["unit"].orEmpty(), ms))
                if (key == "speed" && row["source"].orEmpty().startsWith("ecu"))
                    speedDistance.add(Reading(key, value, row["unit"].orEmpty(), ms))
                firstMs = minOf(firstMs, ms); lastMs = maxOf(lastMs, ms); readings++
                val range = ranges[key]
                if (range == null) ranges[key] = Range(value, value, value, 1, row["unit"].orEmpty())
                else { range.min = minOf(range.min, value); range.max = maxOf(range.max, value); range.sum += value; range.count++ }
                bucket(ms)[key] = value
            }
        }
        directory.listFiles().orEmpty().filter { it.name.startsWith("gps") && it.extension == "csv" }.forEach { file ->
            csvRows(file, lengths[file.name] ?: 0) { row ->
                val ms = row.number("elapsed_ms")?.toLong()
                val lat = row.number("latitude"); val lon = row.number("longitude")
                if (ms != null && lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                    val msl = row.number("altitude_msl_m")
                    val altitude = msl ?: row.number("altitude_wgs84_m")
                    gpsSamples += GpsSample(ms, lat, lon, row.number("accuracy_m"), row.number("speed_kmh"),
                        row.number("speed_accuracy_ms"), altitude,
                        if (msl != null) row.number("msl_accuracy_m") else row.number("vertical_accuracy_m"),
                        if (msl != null) "MSL" else "WGS84")
                    firstMs = minOf(firstMs, ms); lastMs = maxOf(lastMs, ms)
                    row.number("speed_kmh")?.let { bucket(ms)["gps_speed"] = it }
                    altitude?.let { bucket(ms)["altitude"] = it }
                }
            }
        }
        val ordered = gpsSamples.sortedBy { it.elapsedMs }.distinctBy { it.elapsedMs }
        val referenceBreaks = mutableSetOf<Long>()
        var reference: String? = null
        for (sample in ordered) {
            if (sample.altitudeM != null) {
                if (reference != null && reference != sample.altitudeReference) referenceBreaks += sample.elapsedMs / 5000
                reference = sample.altitudeReference
            }
        }
        val tracker = TerrainTracker()
        ordered.forEach { tracker.add(it) }
        val hasAltitude = ordered.any { it.altitudeM != null }
        val duration = meta.optLong("duration_seconds").coerceAtLeast(if (firstMs != Long.MAX_VALUE) (lastMs - firstMs) / 1000 else 0)
        fun numeric(key: String) = (meta.opt(key) as? Number)?.toDouble()
        val covered = numeric("fuel_covered_seconds") ?: 0.0
        val injectionCovered = numeric("injection_covered_seconds")
        val points = buckets.entries.toList().let { values ->
            val step = (values.size / 1800 + 1)
            val required = values.indices.filter { values[it].key in referenceBreaks }
                .flatMap { listOf(it - 1, it, it + 1) }.toSet()
            values.filterIndexed { i, _ -> i % step == 0 || i == values.lastIndex || i in required }
        }.map { (bucket, values) ->
            TripChartPoint(((bucket * 5000 - firstMs).coerceAtLeast(0)) / 1000.0,
                values["gps_speed"], values["speed"], values["fuel"], values["coolant"], values["altitude"]?.takeUnless { bucket in referenceBreaks })
        }
        val routeSegments = GpsRouteReader().read(directory, lengths)
        val route = routeSegments.flatten()
        val currentTank = TripConsumptionJson.tank(meta.optJSONObject("tank_level"))
        val lastMeasuredTank = TripConsumptionJson.tank(meta.optJSONObject("last_measured_tank_level"))
        val historicalTank = if (currentTank?.startPercent != null) currentTank else lastMeasuredTank?.copy(
            status = "Última medición válida anterior al reinicio o recuperación") ?: currentTank
        return TripDetails(id = directory.name, started = meta.optString("started"),
            tripTiming = TripTimingJson.decode(meta.optJSONObject("timing")),
            durationSeconds = duration, distanceKm = meta.optDouble("distance_km", tracker.snapshot.distanceKm),
            liters = observedFuelLiters(numeric("estimated_liters"), covered),
            coveragePercent = fuelCoveragePercent(covered, duration),
            terrain = if (hasAltitude) tracker.snapshot else null, route = route, routeSegments = routeSegments, series = points,
            samples = readings + ordered.size, signals = ranges.mapValues { (key, range) ->
                SignalRange(EngineProtocol.label(key), range.unit, range.min, range.max, range.sum / range.count, range.count)
            }, demo = meta.optBoolean("demo"), complete = meta.optBoolean("complete"),
            appliedFuelFactor = if (meta.has("applied_fuel_factor")) meta.optDouble("applied_fuel_factor").takeIf { it.isFinite() && it in 0.5..2.0 } else null,
            injectionLiters = observedFuelLiters(numeric("injection_liters"), injectionCovered),
            injectionCoveragePercent = injectionCovered?.takeIf { duration > 0 }?.let { fuelCoveragePercent(it, duration) },
            consumptionSegment = TripConsumptionJson.segment(meta.optJSONObject("consumption_segment")),
            tankLevel = historicalTank, interrupted = meta.optBoolean("interrupted"), behavior = behavior.snapshot(),
            fuelSources = fuelSources,
            ecuDistance = if (meta.has("ecu_distance")) TripJson.distance(meta.optJSONObject("ecu_distance")) else speedDistance.snapshot,
            gpsCoveredSeconds = tracker.snapshot.distanceCoveredSeconds)
    }
}
