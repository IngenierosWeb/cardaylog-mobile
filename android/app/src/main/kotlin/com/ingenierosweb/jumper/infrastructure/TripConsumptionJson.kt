package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.*
import org.json.JSONObject

internal object TripConsumptionJson {
    private fun JSONObject.optional(key: String): Double? =
        if (!has(key) || isNull(key)) null else getDouble(key).takeIf { it.isFinite() }
    fun settings(settings: TankSettings) = JSONObject().put("capacity_liters", settings.capacityLiters).put("sensor_trusted", settings.sensorTrusted)
    fun counters(value: ConsumptionCounters) = JSONObject().put("liters", value.liters).put("distance_km", value.distanceKm)
        .put("covered_seconds", value.coveredSeconds).put("duration_seconds", value.durationSeconds)
        .put("ecu_distance_km", value.ecuDistanceKm).put("ecu_covered_seconds", value.ecuCoveredSeconds)
        .put("gps_covered_seconds", value.gpsCoveredSeconds)
    fun counters(value: JSONObject?): ConsumptionCounters {
        if (value == null) return ConsumptionCounters()
        fun number(key: String) = requireNotNull(value.optional(key)) { "Contador de tramo inválido" }.also { require(it >= 0) }
        return ConsumptionCounters(number("liters"), number("distance_km"), number("covered_seconds"), number("duration_seconds"),
            value.optional("ecu_distance_km"), value.optional("ecu_covered_seconds"), value.optional("gps_covered_seconds"))
    }
    fun segment(value: ConsumptionSegment?): JSONObject? = value?.let {
        JSONObject().put("liters", it.liters).put("distance_km", it.distanceKm).put("duration_seconds", it.durationSeconds)
            .put("coverage_percent", it.coveragePercent).put("l_100_km", it.l100Km).put("calibrated", it.calibrated).put("message", it.message)
            .put("distance_source", it.distanceSource)
    }
    fun segment(value: JSONObject?): ConsumptionSegment? = value?.let {
        val coverage = it.optDouble("coverage_percent", 0.0)
        val source = it.optString("distance_source").takeIf { name -> name in setOf("ECU", "GPS") }
        ConsumptionSegment(observedFuelLiters(it.optional("liters"), coverage), it.optional("distance_km"), it.optDouble("duration_seconds", 0.0),
            coverage, it.optional("l_100_km")?.takeIf { coverage + 1e-9 >= 80.0 && source != null },
            it.optBoolean("calibrated"), if (source != null) it.optString("message")
                else "Distancia histórica sin cobertura validada; media no disponible",
            source)
    }
    fun tank(value: TankLevelSnapshot?): JSONObject? = value?.let {
        JSONObject().put("raw_percent", it.rawPercent).put("stable_percent", it.stablePercent).put("start_percent", it.startPercent)
            .put("start_distance_km", it.startDistanceKm).put("end_distance_km", it.endDistanceKm).put("used_liters", it.usedLiters)
            .put("distance_km", it.distanceKm).put("l_100_km", it.l100Km).put("status", it.status).put("stable_elapsed_ms", it.stableElapsedMs)
    }
    fun tank(value: JSONObject?): TankLevelSnapshot? = value?.let {
        TankLevelSnapshot(it.optional("raw_percent"), it.optional("stable_percent"), it.optional("start_percent"),
            it.optional("start_distance_km"), it.optional("end_distance_km"), it.optional("used_liters"),
            it.optional("distance_km"), it.optional("l_100_km"), it.optString("status"),
            if (it.has("stable_elapsed_ms")) it.optLong("stable_elapsed_ms") else null)
    }
}
