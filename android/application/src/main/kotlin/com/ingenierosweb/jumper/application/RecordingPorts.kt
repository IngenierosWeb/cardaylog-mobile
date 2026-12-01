package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*

interface RefuelRepository {
    fun load(): List<RefuelEntry>
    fun add(odometerKm: Double, liters: Double, full: Boolean, observation: FuelObservation,
        pricePerLiterEur: Double? = null, odometerSource: String = "manual", odometerReadingUtc: String? = null): List<RefuelEntry>
    fun removeLast(): List<RefuelEntry>
}

interface FuelObservationSource {
    fun fuelObservation(includeActive: Boolean = false): FuelObservation
}

interface TankSettingsRepository {
    fun load(): TankSettings
    fun save(settings: TankSettings)
}

interface TripCheckpointRepository {
    fun checkpoint(checkpoint: RecordingCheckpoint)
}
