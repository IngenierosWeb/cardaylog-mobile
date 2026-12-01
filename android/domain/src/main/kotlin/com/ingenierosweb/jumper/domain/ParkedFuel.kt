package com.ingenierosweb.jumper.domain

import java.time.Instant
import kotlin.math.abs

data class ParkedFuelPoint(val percent: Double, val odometerKm: Double, val utc: String, val capacityLiters: Double)
data class ParkedFuelChange(val from: ParkedFuelPoint, val to: ParkedFuelPoint, val liters: Double)
data class ParkedFuelSnapshot(
    val baseline: ParkedFuelPoint? = null,
    val lastChange: ParkedFuelChange? = null,
    val status: String = "Esperando una referencia estable en parado",
)

/** A tank-level difference at unchanged vehicle mileage; its cause and precision remain unknown. */
class ParkedFuelTracker(private val settings: TankSettings, seed: ParkedFuelSnapshot = ParkedFuelSnapshot()) {
    private val capacity = settings.capacityLiters?.takeIf { it.isFinite() && it in 1.0..500.0 }
    private val enabled = settings.sensorTrusted && capacity != null
    private var window = TankLevelTracker(settings)
    private var lastNowMs: Long? = null
    private var lastLevelMs: Long? = null
    var snapshot = ParkedFuelSnapshot(
        baseline = seed.baseline?.takeIf { enabled && valid(it) && it.capacityLiters == capacity },
        lastChange = seed.lastChange?.takeIf(::valid),
        status = waitingStatus(),
    )
        private set

    fun recordReading(reading: Reading, odometer: Reading?, speed: Reading?, utc: String,
        nowMs: Long = reading.elapsedMs): ParkedFuelSnapshot {
        if (nowMs < 0 || lastNowMs?.let { nowMs < it } == true) return snapshot
        lastNowMs = nowMs
        if (!enabled) return snapshot
        val stationarySpeed = speed?.takeIf { fresh(it, "speed", "km/h", nowMs, 10_000) }?.value
        if (stationarySpeed != null && stationarySpeed > 1.0) {
            window = TankLevelTracker(settings)
            snapshot = snapshot.copy(baseline = null, status = "En movimiento; se tomará otra referencia al parar")
            return snapshot
        }
        val mileage = odometer?.takeIf { fresh(it, "odometer", "km", nowMs, 90_000) }?.value
        if (stationarySpeed == null || mileage == null) {
            window = TankLevelTracker(settings)
            snapshot = snapshot.copy(status = "Esperando velocidad y odómetro recientes de la ECU")
            return snapshot
        }
        if (reading.key != "fuel_level") {
            window.observeMotion(nowMs, stationarySpeed)
            return snapshot
        }
        if (!fresh(reading, "fuel_level", "%", nowMs, 10_000) || reading.value > 100.0 ||
            lastLevelMs?.let { reading.elapsedMs <= it } == true || parseUtc(utc) == null) {
            window = TankLevelTracker(settings)
            snapshot = snapshot.copy(status = "Lectura o fecha de nivel inválida; esperando otra ventana estable")
            return snapshot
        }
        lastLevelMs = reading.elapsedMs
        // Arrival time keeps the sampling window in the current process's monotonic clock.
        val stable = window.add(TankLevelSample(reading.value, nowMs, mileage, stationarySpeed))
        if (stable.stableElapsedMs != nowMs || stable.stablePercent == null) {
            snapshot = snapshot.copy(status = stable.status)
            return snapshot
        }
        val point = ParkedFuelPoint(stable.stablePercent, mileage, utc, checkNotNull(capacity))
        window = TankLevelTracker(settings)
        accept(point)
        return snapshot
    }

    /** Repostaje or configuration changes break the comparison, preserving the dated last result. */
    fun reset(): ParkedFuelSnapshot {
        window = TankLevelTracker(settings)
        snapshot = snapshot.copy(baseline = null, status = waitingStatus())
        return snapshot
    }

    private fun accept(point: ParkedFuelPoint) {
        val before = snapshot.baseline
        if (before == null) {
            snapshot = snapshot.copy(baseline = point, status = "Referencia estable guardada para la próxima apertura o parada")
            return
        }
        if (checkNotNull(parseUtc(point.utc)) <= checkNotNull(parseUtc(before.utc))) {
            snapshot = snapshot.copy(status = "La fecha no avanza; se conserva la referencia anterior")
            return
        }
        val deltaKm = point.odometerKm - before.odometerKm
        val deltaPercent = before.percent - point.percent
        when {
            before.capacityLiters != point.capacityLiters || abs(deltaKm) > 0.1 + EPSILON || deltaKm < -EPSILON -> {
                snapshot = snapshot.copy(baseline = point, status = "El odómetro o la capacidad ha cambiado; nueva referencia estable")
            }
            deltaPercent <= -2.0 + EPSILON -> {
                snapshot = snapshot.copy(baseline = point, status = "El nivel ha subido; nueva referencia estable")
            }
            deltaPercent + EPSILON >= 2.0 -> {
                val change = ParkedFuelChange(before, point, point.capacityLiters * deltaPercent / 100.0)
                snapshot = snapshot.copy(baseline = point, lastChange = change,
                    status = "Bajada orientativa del depósito en parado; origen sin confirmar")
            }
            else -> snapshot = snapshot.copy(status = "Variación inferior a 2 puntos; se conserva la referencia para comparar")
        }
    }

    private fun waitingStatus(): String = when {
        !settings.sensorTrusted -> "Aforador desactivado; no se estima gasto estacionario"
        capacity == null -> "Configura la capacidad real del depósito"
        else -> "Esperando una referencia estable en parado"
    }

    private fun fresh(reading: Reading, key: String, unit: String, nowMs: Long, maxAgeMs: Long): Boolean =
        reading.key == key && reading.unit == unit && reading.value.isFinite() && reading.value >= 0 &&
            reading.elapsedMs >= 0 && nowMs - reading.elapsedMs in 0L..maxAgeMs

    private fun valid(point: ParkedFuelPoint): Boolean = point.percent.isFinite() && point.percent in 0.0..100.0 &&
        point.odometerKm.isFinite() && point.odometerKm >= 0 && point.capacityLiters.isFinite() &&
        point.capacityLiters in 1.0..500.0 && parseUtc(point.utc) != null

    private fun valid(change: ParkedFuelChange): Boolean = valid(change.from) && valid(change.to) &&
        change.from.capacityLiters == change.to.capacityLiters &&
        abs(change.to.odometerKm - change.from.odometerKm) <= 0.1 + EPSILON &&
        change.to.odometerKm + EPSILON >= change.from.odometerKm &&
        checkNotNull(parseUtc(change.to.utc)) > checkNotNull(parseUtc(change.from.utc)) &&
        change.from.percent - change.to.percent + EPSILON >= 2.0 &&
        change.liters.isFinite() && change.liters > 0 &&
        abs(change.liters - change.from.capacityLiters * (change.from.percent - change.to.percent) / 100.0) <= EPSILON

    private fun parseUtc(utc: String): Instant? = runCatching { Instant.parse(utc) }.getOrNull()

    private companion object { const val EPSILON = 0.000000001 }
}
