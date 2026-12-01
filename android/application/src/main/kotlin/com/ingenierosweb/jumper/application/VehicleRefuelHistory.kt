package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.RefuelEntry
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

enum class VehicleHistorySection(val label: String) { TRIPS("Viajes"), REFUELS("Repostajes"), MAINTENANCE("Mantenimiento"), DOCUMENTS("Documentos"), MODULES("Diagnóstico") }

data class RefuelAttachment(val path: String, val sha256: String? = null)

/** Documentary history has optional fields. It is never a fabricated fuel observation for calibration. */
data class VehicleRefuelHistoryEntry(
    val id: String,
    val vin: String,
    val dateTime: String?,
    val odometerKm: Double?,
    val liters: Double,
    val full: Boolean?,
    val paidCents: Long?,
    val pricePerLiterEur: Double?,
    val grossCents: Long? = null,
    val discountCents: Long? = null,
    val approximateDistanceSinceKm: Double? = null,
    val station: String? = null,
    val fuelGrade: String? = null,
    val notes: List<String> = emptyList(),
    val attachments: List<RefuelAttachment> = emptyList(),
    val imported: Boolean = true,
    val timeZoneId: String? = null,
) {
    val missingFields: List<String> get() = buildList {
        if (dateTime == null) add("fecha")
        if (odometerKm == null) add("kilómetros")
        if (full == null) add("depósito completo sin confirmar")
    }
}

object VehicleRefuelHistory {
    fun combine(native: List<RefuelEntry>, imported: List<VehicleRefuelHistoryEntry>, vin: String): List<VehicleRefuelHistoryEntry> {
        val nativeRows = native.map { entry -> VehicleRefuelHistoryEntry(
            "local:${entry.id}", vin, entry.utc, entry.odometerKm, entry.liters, entry.full,
            entry.totalCostEur?.let { BigDecimal.valueOf(it).movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact() },
            entry.pricePerLiterEur, imported = false,
        ) }
        val documentary = imported.filter { it.vin == vin }.distinctBy { it.id }
        // An exact, dated physical fill may already have been entered manually. Keep its originals and native observation.
        val merged = documentary.map { document ->
            val same = nativeRows.firstOrNull { local -> document.odometerKm != null && document.dateTime != null &&
                local.odometerKm == document.odometerKm && kotlin.math.abs(local.liters-document.liters) < 0.000001 &&
                day(local.dateTime, document.timeZoneId) == day(document.dateTime, document.timeZoneId) && local.full == document.full }
            document to same?.id
        }
        val represented = merged.mapNotNull { it.second }.toSet()
        return (nativeRows.filterNot { it.id in represented } + merged.map { it.first })
            .sortedWith(compareByDescending<VehicleRefuelHistoryEntry> { it.dateTime != null }.thenByDescending { it.dateTime }.thenBy { it.id })
    }
    private fun day(date: String?, zone: String?) = date?.let { value ->
        runCatching { Instant.parse(value).atZone(ZoneId.of(zone ?: "UTC")).toLocalDate() }
            .getOrElse { runCatching { LocalDateTime.parse(value).toLocalDate() }.getOrNull() }
    }
}
