package com.ingenierosweb.jumper.infrastructure

import android.location.Location
import android.os.Build
import org.json.JSONObject

data class GpsRecord(
    val elapsedMs: Long, val latitude: Double, val longitude: Double,
    val accuracyM: Double?, val speedKmh: Double? = null, val speedAccuracyMs: Double? = null,
    val fixTimeMs: Long? = null, val altitudeWgs84M: Double? = null, val verticalAccuracyM: Double? = null,
    val altitudeMslM: Double? = null, val mslAccuracyM: Double? = null, val bearingDegrees: Double? = null,
    val bearingAccuracyDegrees: Double? = null, val provider: String? = null, val isMock: Boolean = false,
    val elapsedUncertaintyNs: Double? = null, val extras: String? = null
) {
    companion object {
        fun from(location: Location) = GpsRecord(
            elapsedMs = location.elapsedRealtimeNanos / 1_000_000,
            latitude = location.latitude, longitude = location.longitude,
            accuracyM = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
            speedKmh = if (location.hasSpeed()) location.speed * 3.6 else null,
            speedAccuracyMs = if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond.toDouble() else null,
            fixTimeMs = location.time, altitudeWgs84M = if (location.hasAltitude()) location.altitude else null,
            verticalAccuracyM = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters.toDouble() else null,
            altitudeMslM = if (Build.VERSION.SDK_INT >= 34 && location.hasMslAltitude()) location.mslAltitudeMeters else null,
            mslAccuracyM = if (Build.VERSION.SDK_INT >= 34 && location.hasMslAltitudeAccuracy()) location.mslAltitudeAccuracyMeters.toDouble() else null,
            bearingDegrees = if (location.hasBearing()) location.bearing.toDouble() else null,
            bearingAccuracyDegrees = if (location.hasBearingAccuracy()) location.bearingAccuracyDegrees.toDouble() else null,
            provider = location.provider, isMock = location.isMock,
            elapsedUncertaintyNs = if (location.hasElapsedRealtimeUncertaintyNanos()) location.elapsedRealtimeUncertaintyNanos else null,
            extras = location.extras?.let { bundle ->
                val fields = JSONObject()
                for (key in bundle.keySet()) {
                    @Suppress("DEPRECATION") val value = bundle.get(key)
                    if (value is Number && value.toDouble().isFinite() || value is Boolean || value is String) fields.put(key, value)
                }
                fields.toString()
            }
        )
    }
}
