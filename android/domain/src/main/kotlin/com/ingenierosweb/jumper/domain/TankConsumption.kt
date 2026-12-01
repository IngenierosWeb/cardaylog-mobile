package com.ingenierosweb.jumper.domain

import kotlin.math.max
import kotlin.math.min

data class ConsumptionCounters(
    val liters: Double = 0.0,
    val distanceKm: Double = 0.0,
    val coveredSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val ecuDistanceKm: Double? = null,
    val ecuCoveredSeconds: Double? = null,
    val gpsCoveredSeconds: Double? = null,
)

data class ConsumptionSegment(
    val liters: Double? = null,
    val distanceKm: Double? = null,
    val durationSeconds: Double = 0.0,
    val coveragePercent: Double = 0.0,
    val l100Km: Double? = null,
    val calibrated: Boolean = false,
    val message: String = "Inicia un viaje",
    val distanceSource: String? = null,
)

data class FuelPortion(val liters: Double, val coveredSeconds: Double)

object SegmentConsumption {
    /** Observed linear fuel interval before a reset; never extrapolates across a missing fix. */
    fun fuelBeforeCut(previous: Reading?, next: Reading, cutElapsedMs: Long): FuelPortion? {
        if (previous == null || !previous.isFuelRate() || !next.isFuelRate()) return null
        if (previous.elapsedMs < 0 || next.elapsedMs <= previous.elapsedMs) return null
        val intervalMs = next.elapsedMs - previous.elapsedMs
        if (intervalMs !in 1L..15_000L || cutElapsedMs !in previous.elapsedMs..next.elapsedMs) return null
        val portionMs = cutElapsedMs - previous.elapsedMs
        val rateAtCut = previous.value + (next.value - previous.value) * (portionMs.toDouble() / intervalMs)
        val liters = (previous.value * 0.5 + rateAtCut * 0.5) * (portionMs / 3_600_000.0)
        return FuelPortion(liters, portionMs / 1000.0)
    }

    /** Inputs already use the trip's frozen fuel factor, if any. Reset only changes baseline. */
    fun calculate(baseline: ConsumptionCounters, current: ConsumptionCounters, calibrated: Boolean = false): ConsumptionSegment {
        val liters = difference(baseline.liters, current.liters)
        val gpsKilometers = difference(baseline.distanceKm, current.distanceKm)
        val duration = difference(baseline.durationSeconds, current.durationSeconds)
        val covered = difference(baseline.coveredSeconds, current.coveredSeconds)
        val initialBaseline = baseline.durationSeconds == 0.0 && baseline.distanceKm == 0.0
        fun optionalDifference(before: Double?, after: Double?): Double? {
            if (after == null) return null
            val start = before ?: if (initialBaseline) 0.0 else return null
            return difference(start, after)
        }
        val ecuKm = optionalDifference(baseline.ecuDistanceKm, current.ecuDistanceKm)
        val ecuSeconds = optionalDifference(baseline.ecuCoveredSeconds, current.ecuCoveredSeconds)
        val distance = DistanceForConsumption.pick(
            if (ecuKm != null && ecuSeconds != null) DistanceSnapshot(ecuKm, ecuSeconds) else null,
            gpsKilometers, optionalDifference(baseline.gpsCoveredSeconds, current.gpsCoveredSeconds), duration,
        )
        val kilometers = distance?.distanceKm ?: gpsKilometers
        val coherentCoverage = duration != null && covered != null && covered <= duration + EPSILON
        val coverage = if (duration != null && duration > 0 && covered != null) {
            (covered / duration * 100).coerceIn(0.0, 100.0)
        } else 0.0
        val average = if (liters != null && kilometers != null && kilometers + EPSILON >= 0.1 &&
            distance != null && coherentCoverage && coverage + EPSILON >= 80.0) {
            (liters / kilometers * 100).takeIf { it.isFinite() }
        } else null
        return ConsumptionSegment(
            liters = observedFuelLiters(liters, covered),
            distanceKm = kilometers,
            durationSeconds = duration ?: 0.0,
            coveragePercent = coverage,
            l100Km = average,
            calibrated = calibrated,
            distanceSource = distance?.source,
            message = when {
                liters == null || kilometers == null || !coherentCoverage -> "Contadores incompletos o incoherentes; media no disponible"
                duration == 0.0 -> "Tramo recién iniciado"
                kilometers + EPSILON < 0.1 -> "Se necesitan al menos 0,1 km para calcular la media"
                coverage + EPSILON < 80.0 -> "Cobertura de combustible inferior al 80 %; media no disponible"
                distance == null -> "Distancia sin cobertura del 98 %; media no disponible"
                average == null -> "Media no disponible"
                calibrated -> "Consumo ECU ajustado con el factor fijado del viaje"
                else -> "Consumo ECU original del tramo"
            },
        )
    }

    private fun difference(baseline: Double, current: Double): Double? =
        if (baseline.isFinite() && current.isFinite() && baseline >= 0 && current >= baseline) current - baseline else null

    private fun Reading.isFuelRate(): Boolean = key == "fuel" && unit == "l/h" && value.isFinite() && value >= 0

    private const val EPSILON = 0.000000001
}

data class TankSettings(val capacityLiters: Double? = null, val sensorTrusted: Boolean = false)
data class TankLevelSample(val percent: Double, val elapsedMs: Long, val distanceKm: Double, val speedKmh: Double?)
data class TankLevelSnapshot(
    val rawPercent: Double? = null,
    val stablePercent: Double? = null,
    val startPercent: Double? = null,
    val startDistanceKm: Double? = null,
    val endDistanceKm: Double? = null,
    val usedLiters: Double? = null,
    val distanceKm: Double? = null,
    val l100Km: Double? = null,
    val status: String = "Aforador desactivado",
    val stableElapsedMs: Long? = null,
)

/**
 * An optional, approximate change between stationary stops; never an instantaneous flow.
 * Each stable point needs >=3 readings spanning >=20 s with a <=1 percentage-point
 * spread. The last 256 readings provide the median; extrema cover the entire candidate
 * window, so eviction cannot hide noise. A fresh window follows each stable point.
 * A new instance is required after refueling, reset or recovery.
 */
class TankLevelTracker(private val settings: TankSettings = TankSettings()) {
    private val capacity = settings.capacityLiters?.takeIf { it.isFinite() && it > 0 }
    var snapshot: TankLevelSnapshot = TankLevelSnapshot(status = when {
        !settings.sensorTrusted -> "Aforador desactivado"
        capacity == null -> "Configura la capacidad real del depósito"
        else -> "Esperando un nivel estable en parado"
    })
        private set

    private val window = ArrayDeque<Double>()
    private var windowStartedMs: Long? = null
    private var windowMin = Double.POSITIVE_INFINITY
    private var windowMax = Double.NEGATIVE_INFINITY
    private var lastElapsedMs: Long? = null
    private var lastMotionMs: Long? = null
    private var lastDistanceKm: Double? = null
    private var suspended = false

    /** Independent speed updates interrupt parking without inventing a fuel-level fix. */
    fun observeMotion(elapsedMs: Long, speedKmh: Double?): TankLevelSnapshot {
        if (elapsedMs < 0 || lastMotionMs?.let { elapsedMs <= it } == true ||
            lastElapsedMs?.let { elapsedMs < it } == true) return snapshot
        lastMotionMs = elapsedMs
        if (!settings.sensorTrusted || capacity == null || suspended) return snapshot
        val problem = motionProblem(speedKmh)
        if (problem != null) {
            resetWindow()
            snapshot = snapshot.copy(status = problem)
        } else if (window.isEmpty()) {
            snapshot = snapshot.copy(status = "Esperando un nivel estable en parado")
        }
        return snapshot
    }

    fun add(sample: TankLevelSample): TankLevelSnapshot {
        if (sample.elapsedMs < 0 || lastElapsedMs?.let { sample.elapsedMs <= it } == true ||
            lastMotionMs?.let { sample.elapsedMs < it } == true) return snapshot
        val gapMs = lastElapsedMs?.let { sample.elapsedMs - it }
        lastElapsedMs = sample.elapsedMs
        snapshot = snapshot.copy(rawPercent = sample.percent.takeIf { it.isFinite() })
        if (!settings.sensorTrusted || capacity == null || suspended) return snapshot

        val problem = when {
            !sample.percent.isFinite() || sample.percent !in 0.0..100.0 -> "Lectura de nivel inválida; esperando otra ventana estable"
            !sample.distanceKm.isFinite() || sample.distanceKm < 0 -> "Distancia no disponible; esperando otra ventana estable"
            lastDistanceKm?.let { sample.distanceKm < it } == true -> "La distancia ha retrocedido; reinicia el tramo"
            else -> motionProblem(sample.speedKmh)
        }
        if (sample.distanceKm.isFinite() && sample.distanceKm >= 0 &&
            lastDistanceKm?.let { sample.distanceKm >= it } != false) lastDistanceKm = sample.distanceKm
        if (problem != null) {
            resetWindow()
            snapshot = snapshot.copy(status = problem)
            return snapshot
        }
        if (gapMs != null && gapMs > 30_000) resetWindow()
        if (max(windowMax, sample.percent) - min(windowMin, sample.percent) > 1.0 + EPSILON) resetWindow()
        append(sample)
        val elapsedMs = sample.elapsedMs - windowStartedMs!!
        if (window.size >= 3 && elapsedMs >= 20_000) {
            val sorted = window.sorted()
            val mid = sorted.size / 2
            val median = if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
            acceptStable(sample, median)
            resetWindow()
            append(sample)
        } else {
            snapshot = snapshot.copy(status = "Esperando al menos 20 s y tres lecturas estables en parado")
        }
        return snapshot
    }

    private fun acceptStable(sample: TankLevelSample, percent: Double) {
        val startPercent = snapshot.startPercent
        val startDistance = snapshot.startDistanceKm
        snapshot = snapshot.copy(stablePercent = percent, stableElapsedMs = sample.elapsedMs)
        if (startPercent == null || startDistance == null) {
            snapshot = snapshot.copy(
                startPercent = percent, startDistanceKm = sample.distanceKm, endDistanceKm = sample.distanceKm,
                status = "Nivel de salida estable; la próxima parada permitirá comparar",
            )
            return
        }
        val kilometers = sample.distanceKm - startDistance
        val drop = startPercent - percent
        if (drop <= -2.0 + EPSILON) {
            suspended = true
            snapshot = snapshot.copy(
                endDistanceKm = sample.distanceKm, distanceKm = kilometers, usedLiters = null, l100Km = null,
                status = "El nivel ha aumentado: posible repostaje o lectura incoherente; reinicia el tramo",
            )
            return
        }
        val used = if (drop + EPSILON >= 2.0) capacity!! * (drop / 100.0) else null
        val average = if (used != null && kilometers + EPSILON >= 1.0) {
            (used / kilometers * 100.0).takeIf { it.isFinite() }
        } else null
        snapshot = snapshot.copy(
            endDistanceKm = sample.distanceKm, distanceKm = kilometers, usedLiters = used, l100Km = average,
            status = when {
                used == null -> "Variación inferior a 2 puntos; consumo de depósito no disponible"
                kilometers + EPSILON < 1.0 -> "Variación orientativa; se necesita al menos 1 km entre paradas"
                average == null -> "Media de depósito no disponible"
                else -> "Variación orientativa del depósito entre paradas; no es el viaje completo"
            },
        )
    }

    private fun append(sample: TankLevelSample) {
        if (windowStartedMs == null) windowStartedMs = sample.elapsedMs
        windowMin = min(windowMin, sample.percent)
        windowMax = max(windowMax, sample.percent)
        if (window.size >= MAX_WINDOW_READINGS) window.removeFirst()
        window.addLast(sample.percent)
    }

    private fun resetWindow() {
        window.clear()
        windowStartedMs = null
        windowMin = Double.POSITIVE_INFINITY
        windowMax = Double.NEGATIVE_INFINITY
    }

    private fun motionProblem(speedKmh: Double?): String? = when {
        speedKmh == null || !speedKmh.isFinite() || speedKmh < 0 -> "Velocidad desconocida; esperando una parada"
        speedKmh > 1.0 -> "En movimiento; esperando otra parada estable"
        else -> null
    }

    private companion object {
        const val MAX_WINDOW_READINGS = 256
        const val EPSILON = 0.000000001
    }
}
