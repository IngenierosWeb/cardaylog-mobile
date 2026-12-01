package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.ElevationPoint
import com.ingenierosweb.jumper.domain.TerrainSnapshot
import org.json.JSONArray
import org.json.JSONObject

internal object TripJson {
    fun distance(value: com.ingenierosweb.jumper.domain.DistanceSnapshot) = JSONObject()
        .put("distance_km", value.distanceKm).put("covered_seconds", value.coveredSeconds)
    fun distance(value: JSONObject?): com.ingenierosweb.jumper.domain.DistanceSnapshot {
        fun number(key: String) = value?.optDouble(key)?.takeIf { it.isFinite() && it >= 0 } ?: 0.0
        return com.ingenierosweb.jumper.domain.DistanceSnapshot(number("distance_km"), number("covered_seconds"))
    }
    fun terrain(value: TerrainSnapshot): JSONObject = JSONObject()
        .put("distance_km", value.distanceKm).put("ascent_m", value.ascentM).put("descent_m", value.descentM)
        .put("altitude_m", value.altitudeM).put("vertical_accuracy_m", value.verticalAccuracyM)
        .put("altitude_reference", value.altitudeReference).put("grade_percent", value.gradePercent)
        .put("slope", value.slopeLabel).put("elevation_coverage_km", value.elevationCoverageKm)
        .put("distance_covered_seconds", value.distanceCoveredSeconds).put("moving_seconds", value.movingSeconds)
        .put("stopped_seconds", value.stoppedSeconds).put("max_speed_kmh", value.maxSpeedKmh)
        .put("profile", JSONArray(value.profile.map { JSONObject().put("km", it.distanceKm).put("m", it.altitudeM) }))
    fun terrain(value: JSONObject?, distance: Double = 0.0): TerrainSnapshot {
        if (value == null) return TerrainSnapshot(distanceKm = distance)
        fun optional(key: String) = if (value.has(key) && !value.isNull(key)) value.optDouble(key).takeIf { it.isFinite() } else null
        val points = value.optJSONArray("profile")
        return TerrainSnapshot(distanceKm = value.optDouble("distance_km", distance),
            ascentM = value.optDouble("ascent_m", 0.0), descentM = value.optDouble("descent_m", 0.0),
            altitudeM = optional("altitude_m"), verticalAccuracyM = optional("vertical_accuracy_m"),
            altitudeReference = value.optString("altitude_reference", "WGS84"), gradePercent = optional("grade_percent"),
            slopeLabel = value.optString("slope", "Sin altitud"), elevationCoverageKm = value.optDouble("elevation_coverage_km", 0.0),
            distanceCoveredSeconds = value.optDouble("distance_covered_seconds", 0.0),
            movingSeconds = value.optDouble("moving_seconds", 0.0), stoppedSeconds = value.optDouble("stopped_seconds", 0.0),
            maxSpeedKmh = value.optDouble("max_speed_kmh", 0.0),
            profile = if (points == null) emptyList() else (0 until points.length()).map { i ->
                points.getJSONObject(i).let { ElevationPoint(it.getDouble("km"), it.getDouble("m")) }
            })
    }
}
