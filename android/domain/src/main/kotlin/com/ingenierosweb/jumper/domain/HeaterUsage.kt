package com.ingenierosweb.jumper.domain

import java.time.Instant
import kotlin.math.abs
import kotlin.math.max

enum class HeaterFuelSource { UNKNOWN, MEASURED, ESTIMATED, STATIONARY_DROP }

data class HeaterUsageDraft(
    val travel: String = "",
    val daysUsed: Int = 1,
    val hours: Double? = null,
    val measuredLiters: Double? = null,
    val pricePerLiterEur: Double? = null,
    val useParkedDrop: Boolean = false,
    val engineOffConfirmed: Boolean = false,
)

data class HeaterUsageEntry(
    val id: String,
    val utc: String,
    val travel: String,
    val tripId: String?,
    val daysUsed: Int,
    val hours: Double?,
    val liters: Double?,
    val source: HeaterFuelSource,
    val pricePerLiterEur: Double?,
    val referenceRateLph: Double?,
    val parkedDropKey: String?,
) {
    val costEur: Double? get() = liters?.let { amount -> pricePerLiterEur?.let { amount * it } }
}

data class HeaterUsageSummary(
    val entries: Int,
    val daysUsed: Int,
    val hours: Double,
    val liters: Double?,
    val costEur: Double?,
    val measuredEntries: Int,
    val estimatedEntries: Int,
    val pendingEntries: Int,
    val pricedEntries: Int,
    val learnedRateLph: Double?,
)

object HeaterUsage {
    fun create(entries: List<HeaterUsageEntry>, draft: HeaterUsageDraft, id: String, utc: String,
        tripId: String?, parkedDrop: ParkedFuelChange?): HeaterUsageEntry {
        validate(entries)
        val others = entries.filterNot { it.id == id }
        require(draft.daysUsed in 1..366) { "Indica entre 1 y 366 días de uso" }
        positive(draft.hours, "horas")
        require(draft.hours == null || draft.hours <= 24.0 * draft.daysUsed) { "Las horas superan los días de uso" }
        positive(draft.measuredLiters, "litros medidos")
        positive(draft.pricePerLiterEur, "precio por litro")
        val savedUtc = parseUtc(utc)
        val rate = learnedRate(others.filter { parseUtc(it.utc) <= savedUtc })
        var reference: Double? = null
        var dropKey: String? = null
        val source: HeaterFuelSource
        val liters: Double?
        when {
            draft.useParkedDrop -> {
                require(draft.engineOffConfirmed) { "Confirma que el motor estuvo apagado durante toda la comparación" }
                require(draft.measuredLiters == null) { "Elige litros medidos o bajada del aforador" }
                val existing = entries.firstOrNull { it.id == id && it.source == HeaterFuelSource.STATIONARY_DROP }
                if (existing != null) {
                    dropKey = existing.parkedDropKey
                    liters = existing.liters
                } else {
                    requireNotNull(parkedDrop) { "No hay una bajada fiable disponible" }
                    validateDrop(parkedDrop, savedUtc)
                    dropKey = parkedDrop.from.utc + "|" + parkedDrop.to.utc
                    liters = parkedDrop.liters
                }
                require(others.none { it.parkedDropKey == dropKey }) { "Esta comparación ya está asignada a otro registro" }
                source = HeaterFuelSource.STATIONARY_DROP
            }
            draft.measuredLiters != null -> {
                source = HeaterFuelSource.MEASURED
                liters = draft.measuredLiters
            }
            draft.hours != null && rate != null -> {
                source = HeaterFuelSource.ESTIMATED
                reference = rate
                liters = draft.hours * rate
            }
            else -> {
                source = HeaterFuelSource.UNKNOWN
                liters = null
            }
        }
        val entry = HeaterUsageEntry(id, utc, draft.travel.trim(), tripId?.trim()?.takeIf { it.isNotEmpty() },
            draft.daysUsed, draft.hours, liters, source, draft.pricePerLiterEur, reference, dropKey)
        validate(others + entry)
        return entry
    }

    fun validate(entries: List<HeaterUsageEntry>) {
        val ids = mutableSetOf<String>()
        val claimedDrops = mutableSetOf<String>()
        for (entry in entries) {
            bounded(entry.id, 160, allowEmpty = false)
            require(ids.add(entry.id)) { "Identificador de calefacción duplicado" }
            val utc = parseUtc(entry.utc)
            bounded(entry.travel, 120)
            entry.tripId?.let { bounded(it, 160, allowEmpty = false) }
            require(entry.daysUsed in 1..366) { "Días de calefacción inválidos" }
            positive(entry.hours, "horas")
            require(entry.hours == null || entry.hours <= 24.0 * entry.daysUsed) { "Horas de calefacción inválidas" }
            positive(entry.liters, "litros")
            positive(entry.pricePerLiterEur, "precio por litro")
            positive(entry.referenceRateLph, "referencia")
            require(entry.costEur?.isFinite() != false) { "Coste de calefacción fuera de rango" }
            when (entry.source) {
                HeaterFuelSource.UNKNOWN -> require(entry.liters == null && entry.referenceRateLph == null && entry.parkedDropKey == null) {
                    "Un registro pendiente no puede contener litros calculados" }
                HeaterFuelSource.MEASURED -> require(entry.liters != null && entry.referenceRateLph == null && entry.parkedDropKey == null) {
                    "Medida de calefacción incoherente" }
                HeaterFuelSource.ESTIMATED -> {
                    require(entry.hours != null && entry.liters != null && entry.referenceRateLph != null && entry.parkedDropKey == null) {
                        "Estimación de calefacción incompleta" }
                    val expected = entry.hours * entry.referenceRateLph
                    require(expected.isFinite() && close(entry.liters, expected)) { "Estimación de calefacción incoherente" }
                }
                HeaterFuelSource.STATIONARY_DROP -> {
                    require(entry.liters != null && entry.referenceRateLph == null && entry.parkedDropKey != null) {
                        "Bajada orientativa incompleta" }
                    val times = entry.parkedDropKey.split('|')
                    require(times.size == 2) { "Comparación de depósito inválida" }
                    val from = parseUtc(times[0])
                    val to = parseUtc(times[1])
                    require(from < to && to <= utc) { "Fechas de comparación inválidas" }
                    require(claimedDrops.add(entry.parkedDropKey)) { "Comparación de depósito duplicada" }
                }
            }
        }
        require(entries.sumOf { it.daysUsed.toLong() } <= Int.MAX_VALUE) { "Días acumulados fuera de rango" }
        finiteSum(entries.mapNotNull { it.hours })
        finiteSum(entries.mapNotNull { it.liters })
        finiteSum(entries.mapNotNull { it.costEur })
        learnedRate(entries)
    }

    fun summary(entries: List<HeaterUsageEntry>): HeaterUsageSummary {
        validate(entries)
        val knownLiters = entries.mapNotNull { it.liters }
        val knownCosts = entries.mapNotNull { it.costEur }
        return HeaterUsageSummary(entries.size, entries.sumOf { it.daysUsed }, finiteSum(entries.mapNotNull { it.hours }),
            knownLiters.takeIf { it.isNotEmpty() }?.let(::finiteSum),
            knownCosts.takeIf { it.isNotEmpty() }?.let(::finiteSum),
            entries.count { it.source == HeaterFuelSource.MEASURED },
            entries.count { it.source == HeaterFuelSource.ESTIMATED || it.source == HeaterFuelSource.STATIONARY_DROP },
            entries.count { it.source == HeaterFuelSource.UNKNOWN }, knownCosts.size, learnedRate(entries))
    }

    private fun learnedRate(entries: List<HeaterUsageEntry>): Double? {
        val measurements = entries.filter { it.source == HeaterFuelSource.MEASURED && it.hours != null }
        if (measurements.isEmpty()) return null
        val liters = finiteSum(measurements.map { checkNotNull(it.liters) })
        val hours = finiteSum(measurements.map { checkNotNull(it.hours) })
        return (liters / hours).also { require(it.isFinite() && it > 0) { "Referencia de calefacción fuera de rango" } }
    }

    private fun validateDrop(drop: ParkedFuelChange, now: Instant) {
        for (point in listOf(drop.from, drop.to)) {
            require(point.percent.isFinite() && point.percent in 0.0..100.0 &&
                point.odometerKm.isFinite() && point.odometerKm >= 0 &&
                point.capacityLiters.isFinite() && point.capacityLiters in 1.0..500.0) { "Referencia de depósito inválida" }
        }
        val from = parseUtc(drop.from.utc)
        val to = parseUtc(drop.to.utc)
        require(from < to && to <= now) { "La comparación debe terminar antes de guardar" }
        require(drop.from.capacityLiters == drop.to.capacityLiters &&
            abs(drop.to.odometerKm - drop.from.odometerKm) <= 0.1 + EPSILON &&
            drop.to.odometerKm + EPSILON >= drop.from.odometerKm &&
            drop.from.percent - drop.to.percent + EPSILON >= 2.0) { "La comparación no corresponde a una bajada en parado" }
        positive(drop.liters, "bajada del depósito")
        val expected = drop.from.capacityLiters * (drop.from.percent - drop.to.percent) / 100.0
        require(close(drop.liters, expected)) { "Litros de la comparación incoherentes" }
    }

    private fun bounded(value: String, maxLength: Int, allowEmpty: Boolean = true) {
        require(value == value.trim() && value.length <= maxLength && (allowEmpty || value.isNotEmpty())) {
            "Texto del registro de calefacción inválido" }
    }

    private fun parseUtc(value: String): Instant {
        bounded(value, 64, allowEmpty = false)
        return requireNotNull(runCatching { Instant.parse(value) }.getOrNull()) { "Fecha de calefacción inválida" }
    }

    private fun positive(value: Double?, field: String) {
        require(value == null || (value.isFinite() && value > 0)) { "Indica $field positivos y finitos" }
    }

    private fun finiteSum(values: List<Double>): Double = values.sum().also {
        require(it.isFinite()) { "Total de calefacción fuera de rango" }
    }

    private fun close(first: Double, second: Double): Boolean = abs(first - second) <= EPSILON * max(1.0, max(abs(first), abs(second)))
    private const val EPSILON = 0.000000001
}
