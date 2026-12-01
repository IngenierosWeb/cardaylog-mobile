package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*

data class RefuelingResult(val entries: List<RefuelEntry>, val calibration: CalibrationStatus)

class Refueling(
    private val repository: RefuelRepository,
    private val observations: FuelObservationSource,
    private val auxiliaryConsumerPresent: Boolean = false,
    private val heaterFuelSupply: HeaterFuelSupply = HeaterFuelSupply.MAIN_TANK,
) {
    fun load(): RefuelingResult = result(repository.load())

    fun add(odometerKm: Double, liters: Double, full: Boolean, recording: Boolean,
        pricePerLiterEur: Double? = null, odometerSource: String = "manual", odometerReadingUtc: String? = null,
        stationary: Boolean = false): RefuelingResult {
        check(!recording || stationary) { "Para guardar el repostaje, detén la furgo o finaliza el viaje" }
        return result(repository.add(odometerKm, liters, full, observations.fuelObservation(includeActive = recording),
            pricePerLiterEur, odometerSource, odometerReadingUtc))
    }

    fun removeLast(recording: Boolean): RefuelingResult {
        check(!recording) { "Finaliza el viaje antes de corregir los repostajes" }
        return result(repository.removeLast())
    }

    private fun result(entries: List<RefuelEntry>) = RefuelingResult(entries, FuelCalibration.evaluate(entries, auxiliaryConsumerPresent, heaterFuelSupply))
}

object RefuelEligibility {
    fun stationary(state: AppState, elapsedMs: Long): Boolean {
        if (!state.recording || state.demo) return false
        val vehicleSpeed = state.readings["speed"]?.takeIf {
            it.unit == "km/h" && elapsedMs - it.elapsedMs in 0L..15_000L
        }?.value ?: return false
        if (!vehicleSpeed.isFinite() || vehicleSpeed < 0 || vehicleSpeed >= 3) return false
        val gpsSpeed = state.gpsSpeed?.takeIf { elapsedMs - state.gpsElapsedMs in 0L..10_000L }
        return gpsSpeed == null || (gpsSpeed.isFinite() && gpsSpeed >= 0 && gpsSpeed < 3)
    }
}
