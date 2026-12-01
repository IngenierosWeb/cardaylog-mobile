package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*

/** Only recording data crosses the persistence boundary; screen and connection state do not. */
data class RecordingCheckpoint(
    val distanceKm: Double,
    val liters: Double,
    val durationSeconds: Long,
    val fuelCoveredSeconds: Double,
    val terrain: TerrainSnapshot,
    val appliedFuelFactor: Double?,
    val calibrationPeriods: Int,
    val injectionLiters: Double,
    val injectionCoveredSeconds: Double,
    val consumptionBaseline: ConsumptionCounters,
    val consumptionSegment: ConsumptionSegment?,
    val tankSettings: TankSettings,
    val tankLevel: TankLevelSnapshot,
    val startedMs: Long,
    val automatic: Boolean,
    val timing: TripTimingSnapshot = TripTimingSnapshot(),
    val lastVehicleReadingMs: Long? = null,
    val ecuDistance: DistanceSnapshot = DistanceSnapshot(),
    val disconnection: TripDisconnection? = null,
) {
    companion object {
        fun from(state: AppState, startedMs: Long, automatic: Boolean,
                 consumptionBaseline: ConsumptionCounters = ConsumptionCounters(), lastVehicleReadingMs: Long? = null,
                 disconnection: TripDisconnection? = null) = RecordingCheckpoint(
            state.distanceKm, state.liters, state.durationSeconds, state.fuelCoveredSeconds,
            state.terrain, state.appliedFuelFactor, if (state.appliedFuelFactor != null) state.calibration.validPeriods else 0,
            state.injectionLiters, state.injectionCoveredSeconds, consumptionBaseline, state.consumptionSegment,
            state.tankSettings, state.tankLevel, startedMs, automatic, state.tripTiming, lastVehicleReadingMs, state.ecuDistance, disconnection,
        )
    }
}
