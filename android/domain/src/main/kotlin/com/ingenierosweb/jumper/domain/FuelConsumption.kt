package com.ingenierosweb.jumper.domain

import java.time.Instant

/** Cumulative observations from complete, real sessions; values are never backfilled. */
data class FuelObservation(
    val distanceKm: Double = 0.0,
    val ecuLiters: Double = 0.0,
    val coveredSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
)

data class RefuelEntry(
    val id: String,
    val utc: String,
    val odometerKm: Double,
    val liters: Double,
    val full: Boolean,
    val observation: FuelObservation = FuelObservation(),
    val pricePerLiterEur: Double? = null,
    val odometerSource: String = "manual",
    val odometerReadingUtc: String? = null,
) {
    val totalCostEur: Double? get() = pricePerLiterEur?.let { (it * liters).takeIf(Double::isFinite) }
}

data class FuelCostSummary(
    val recordedCostEur: Double = 0.0,
    val pricedRefuels: Int = 0,
    val totalRefuels: Int = 0,
    val lastPeriodKm: Double? = null,
    val lastPeriodCostEur: Double? = null,
    val lastPeriodEurPer100Km: Double? = null,
    val lastPeriodPricedRefuels: Int = 0,
    val lastPeriodRefuels: Int = 0,
)

/** Purchase spending and the cost of the latest closed full-to-full period have different scopes. */
object FuelCosts {
    fun evaluate(entries: List<RefuelEntry>): FuelCostSummary {
        var result = FuelCostSummary(entries.sumOf { it.totalCostEur ?: 0.0 },
            entries.count { it.pricePerLiterEur != null }, entries.size)
        var start: RefuelEntry? = null
        val period = mutableListOf<RefuelEntry>()
        for (entry in entries) {
            val opening = start
            if (opening == null) {
                if (entry.full) start = entry
                continue
            }
            period.add(entry)
            if (!entry.full) continue
            val km = entry.odometerKm - opening.odometerKm
            val priced = period.count { it.totalCostEur != null }
            val cost = if (priced == period.size) period.sumOf { checkNotNull(it.totalCostEur) }.takeIf(Double::isFinite) else null
            result = result.copy(lastPeriodKm = km.takeIf { it.isFinite() && it > 0 },
                lastPeriodCostEur = cost,
                lastPeriodEurPer100Km = cost?.takeIf { km > 0 }?.let { (it / km * 100).takeIf(Double::isFinite) },
                lastPeriodPricedRefuels = priced, lastPeriodRefuels = period.size)
            start = entry
            period.clear()
        }
        return result
    }
}

data class CalibrationStatus(
    val factor: Double? = null,
    val realL100Km: Double? = null,
    val periodKm: Double? = null,
    val periodLiters: Double? = null,
    val validPeriods: Int = 0,
    val message: String = "Registra un primer llenado para empezar",
    val recordingCoveragePercent: Double? = null,
    val distanceCoveragePercent: Double? = null,
    val auxiliaryConsumerPresent: Boolean = false,
    val heaterFuelSupply: HeaterFuelSupply = HeaterFuelSupply.MAIN_TANK,
)

object FuelCalibration {
    fun validate(entries: List<RefuelEntry>, entry: RefuelEntry): String? {
        if (entry.id.isBlank()) return "Falta el identificador del repostaje"
        if (entries.any { it.id == entry.id }) return "El repostaje ya existe"
        if (!entry.odometerKm.isFinite() || entry.odometerKm < 0) return "El odómetro debe ser un número positivo o cero"
        if (!entry.liters.isFinite() || entry.liters <= 0) return "Los litros deben ser un número mayor que cero"
        if (entry.pricePerLiterEur?.let { !it.isFinite() || it <= 0 || entry.totalCostEur == null } == true)
            return "El precio por litro debe ser un número mayor que cero"
        if (entry.odometerSource !in setOf("manual", "ecu")) return "El origen del odómetro no es válido"
        val timestamp = parseUtc(entry.utc) ?: return "La fecha UTC no es válida"
        if (entry.odometerSource == "ecu") {
            val observed = entry.odometerReadingUtc?.let(::parseUtc) ?: return "Falta la fecha de lectura del odómetro"
            if (observed > timestamp) return "La lectura del odómetro no puede ser posterior al repostaje"
        } else if (entry.odometerReadingUtc != null) return "Un odómetro manual no lleva fecha de lectura ECU"
        entries.lastOrNull()?.let { previous ->
            if (entry.odometerKm < previous.odometerKm) return "El odómetro no puede retroceder"
            val previousUtc = parseUtc(previous.utc) ?: return "La fecha del repostaje anterior no es válida"
            if (timestamp < previousUtc) return "La fecha no puede ser anterior al último repostaje"
        }
        return null
    }

    /** Entries retain their recorded order. The opening full tank's liters are excluded. */
    fun evaluate(entries: List<RefuelEntry>, auxiliaryConsumerPresent: Boolean = false,
        heaterFuelSupply: HeaterFuelSupply = HeaterFuelSupply.MAIN_TANK): CalibrationStatus {
        val blocksCalibration = auxiliaryConsumerPresent && heaterFuelSupply != HeaterFuelSupply.SEPARATE_TANK
        val auxiliaryMessage = if (heaterFuelSupply == HeaterFuelSupply.UNKNOWN) UNKNOWN_SUPPLY_MESSAGE else AUXILIARY_MESSAGE
        val checked = mutableListOf<RefuelEntry>()
        for (entry in entries) {
            validate(checked, entry)?.let { return CalibrationStatus(message = "Repostaje inválido: $it", auxiliaryConsumerPresent = blocksCalibration, heaterFuelSupply = heaterFuelSupply) }
            checked.add(entry)
        }
        var baseline: RefuelEntry? = null
        var pendingLiters = 0.0
        var referenceLiters = 0.0
        var ecuLiters = 0.0
        var validPeriods = 0
        var status = CalibrationStatus(auxiliaryConsumerPresent = blocksCalibration, heaterFuelSupply = heaterFuelSupply).let {
            if (blocksCalibration) it.copy(message = auxiliaryMessage) else it
        }
        for (entry in checked) {
            val start = baseline
            if (start == null) {
                if (entry.full) {
                    baseline = entry
                    status = status.copy(message = if (blocksCalibration) auxiliaryMessage else "Primer llenado guardado. El siguiente lleno cerrará el periodo")
                }
                continue
            }
            pendingLiters += entry.liters
            if (!entry.full) {
                status = status.copy(message = if (blocksCalibration) auxiliaryMessage else "Repostaje parcial guardado. Completa el depósito para cerrar el periodo")
                continue
            }
            val kilometers = entry.odometerKm - start.odometerKm
            val realConsumption = if (kilometers > 0 && pendingLiters.isFinite()) {
                (pendingLiters / kilometers * 100).takeIf { it.isFinite() }
            } else null
            val observed = difference(start.observation, entry.observation)
            val recordingCoverage = observed?.takeIf { it.durationSeconds > 0 }
                ?.let { finitePercent(it.coveredSeconds / it.durationSeconds)?.coerceAtMost(100.0) }
            val distanceCoverage = observed?.takeIf { kilometers > 0 }
                ?.let { finitePercent(it.distanceKm / kilometers) }
            val rejection = when {
                blocksCalibration -> auxiliaryMessage
                realConsumption == null -> "El periodo necesita distancia y litros válidos"
                kilometers < 50.0 -> "El periodo necesita al menos 50 km para calibrar"
                pendingLiters < 5.0 -> "El periodo necesita al menos 5 litros para calibrar"
                observed == null -> "El registro acumulado es incoherente; se conserva el consumo medido"
                observed.durationSeconds <= 0 || observed.ecuLiters <= 0 -> "Consumo medido; falta registro ECU para calibrar"
                observed.coveredSeconds > observed.durationSeconds -> "La cobertura de registro es incoherente"
                recordingCoverage == null || recordingCoverage + EPSILON < 90.0 -> "Consumo medido; cobertura de registro inferior al 90 %"
                distanceCoverage == null || distanceCoverage < 90.0 - EPSILON || distanceCoverage > 110.0 + EPSILON ->
                    "Consumo medido; distancia GPS y odómetro difieren más del 10 %"
                pendingLiters / observed.ecuLiters !in 0.5..2.0 -> "Consumo medido; factor fuera del intervalo 0,5 a 2"
                else -> null
            }
            if (rejection == null && observed != null) {
                referenceLiters += pendingLiters
                ecuLiters += observed.ecuLiters
                validPeriods++
            }
            val factor = if (validPeriods > 0) (referenceLiters / ecuLiters).takeIf { it.isFinite() } else null
            status = CalibrationStatus(
                factor = factor,
                realL100Km = realConsumption,
                periodKm = kilometers.takeIf { it.isFinite() },
                periodLiters = pendingLiters.takeIf { it.isFinite() },
                validPeriods = validPeriods,
                message = rejection?.let { if (factor != null) "$it. Se conserva la calibración anterior" else it }
                    ?: "Calibración orientativa con $validPeriods periodo(s) válido(s)",
                recordingCoveragePercent = recordingCoverage,
                distanceCoveragePercent = distanceCoverage,
                auxiliaryConsumerPresent = blocksCalibration, heaterFuelSupply = heaterFuelSupply,
            )
            baseline = entry
            pendingLiters = 0.0
        }
        return status
    }

    private fun difference(start: FuelObservation, end: FuelObservation): FuelObservation? {
        val before = listOf(start.distanceKm, start.ecuLiters, start.coveredSeconds, start.durationSeconds)
        val after = listOf(end.distanceKm, end.ecuLiters, end.coveredSeconds, end.durationSeconds)
        if ((before + after).any { !it.isFinite() || it < 0 }) return null
        val delta = before.zip(after) { a, b -> b - a }
        if (delta.any { !it.isFinite() || it < 0 }) return null
        return FuelObservation(delta[0], delta[1], delta[2], delta[3])
    }

    private fun parseUtc(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()
    private fun finitePercent(ratio: Double): Double? = (ratio * 100).takeIf { it.isFinite() }
    private const val UNKNOWN_SUPPLY_MESSAGE = "Alimentación de la calefacción sin confirmar: el ajuste del consumo del motor queda en pausa"
    private const val AUXILIARY_MESSAGE = "El depósito también alimenta la calefacción: el total entre llenados no se usa para ajustar el consumo del motor"
    private const val EPSILON = 0.00000001
}

/** Four-stroke estimate with a verified cylinder count. ECU quantity is mm³ per injection. */
class InjectionFuelEstimator(initialLiters: Double = 0.0, initialCoveredSeconds: Double = 0.0, private val cylinderCount: Int? = null) {
    var liters: Double = initialLiters
        private set
    var coveredSeconds: Double = initialCoveredSeconds
        private set

    private var rpm: Reading? = null
    private var previousRate: Reading? = null
    private var lastRelevantMs: Long? = null
    private var lastInjectionMs: Long? = null

    init {
        require(initialLiters.isFinite() && initialLiters >= 0)
        require(initialCoveredSeconds.isFinite() && initialCoveredSeconds >= 0)
    }

    fun add(reading: Reading): Reading? {
        if (reading.key != "rpm" && reading.key != "injection_total") return null
        if (reading.elapsedMs < 0 || lastRelevantMs?.let { reading.elapsedMs < it } == true) return null
        lastRelevantMs = reading.elapsedMs
        if (reading.key == "rpm") {
            if (rpm?.let { reading.elapsedMs <= it.elapsedMs } == true) return null
            rpm = reading.takeIf { it.unit == "rpm" && it.value.isFinite() && it.value in 0.0..6000.0 }
            if (rpm == null) previousRate = null
            return null
        }
        if (lastInjectionMs?.let { reading.elapsedMs <= it } == true) return null
        lastInjectionMs = reading.elapsedMs
        val recentRpm = rpm?.takeIf { reading.elapsedMs - it.elapsedMs in 0L..3000L }
        if (reading.unit != "mm³/i" || !reading.value.isFinite() || reading.value !in 0.0..200.0 || recentRpm == null) {
            previousRate = null
            return null
        }
        val cylinders = cylinderCount?.takeIf { it in 1..32 } ?: return null
        val rate = Reading("fuel_injection", reading.value * recentRpm.value * cylinders * 30 / 1_000_000, "l/h", reading.elapsedMs)
        previousRate?.let { previous ->
            val intervalMs = rate.elapsedMs - previous.elapsedMs
            if (intervalMs in 1L..15_000L) {
                liters += (previous.value + rate.value) * 0.5 * intervalMs / 3_600_000.0
                coveredSeconds += intervalMs / 1000.0
            }
        }
        previousRate = rate
        return rate
    }
}
