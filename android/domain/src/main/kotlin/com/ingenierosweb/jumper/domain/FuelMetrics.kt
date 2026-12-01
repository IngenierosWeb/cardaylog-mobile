package com.ingenierosweb.jumper.domain

fun fuelCoveragePercent(coveredSeconds: Double, durationSeconds: Long): Double =
    if (coveredSeconds.isFinite() && durationSeconds > 0) (coveredSeconds * 100 / durationSeconds).coerceIn(0.0, 100.0) else 0.0

fun observedFuelLiters(liters: Double?, coverage: Double?): Double? =
    liters?.takeIf { it.isFinite() && it >= 0 && coverage != null && coverage.isFinite() && coverage > 0 }

fun instantaneousConsumption(fuelLph: Double?, speedKmh: Double?): Double? =
    if (fuelLph != null && fuelLph.isFinite() && fuelLph >= 0 && speedKmh != null && speedKmh.isFinite() && speedKmh >= 5)
        fuelLph / speedKmh * 100 else null

fun averageConsumption(liters: Double?, distanceKm: Double, coveragePercent: Double): Double? =
    if (liters != null && liters.isFinite() && liters >= 0 && distanceKm.isFinite() && distanceKm > 0.1 && coveragePercent.isFinite() && coveragePercent >= 80)
        liters / distanceKm * 100 else null

fun calibratedFuel(original: Double?, factor: Double?): Double? {
    if (original == null || !original.isFinite() || original < 0) return null
    val multiplier = factor ?: 1.0
    return (original * multiplier).takeIf { multiplier.isFinite() && multiplier > 0 && it.isFinite() }
}
