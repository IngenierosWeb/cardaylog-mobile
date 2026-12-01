package com.ingenierosweb.jumper.domain

data class DistanceSnapshot(val distanceKm: Double = 0.0, val coveredSeconds: Double = 0.0)

/** Integrates only observed ECU speed intervals; recovery never bridges a stopped recorder. */
class SpeedDistanceTracker(initial: DistanceSnapshot = DistanceSnapshot()) {
    var snapshot: DistanceSnapshot = initial
        private set
    private var previous: Reading? = null
    private var lastElapsedMs: Long? = null

    init {
        require(initial.distanceKm.isFinite() && initial.distanceKm >= 0)
        require(initial.coveredSeconds.isFinite() && initial.coveredSeconds >= 0)
    }

    fun add(reading: Reading): DistanceSnapshot {
        if (reading.key != "speed" || reading.elapsedMs < 0 ||
            lastElapsedMs?.let { reading.elapsedMs <= it } == true) return snapshot
        lastElapsedMs = reading.elapsedMs
        if (reading.unit != "km/h" || !reading.value.isFinite() || reading.value !in 0.0..300.0) {
            previous = null
            return snapshot
        }
        previous?.let { prior ->
            val gapMs = reading.elapsedMs - prior.elapsedMs
            if (gapMs in 1L..5000L) snapshot = DistanceSnapshot(
                snapshot.distanceKm + (prior.value + reading.value) * 0.5 * gapMs / 3_600_000.0,
                snapshot.coveredSeconds + gapMs / 1000.0,
            )
        }
        previous = reading
        return snapshot
    }

    fun breakInterval() {
        previous = null
    }

    companion object {
        fun beforeCut(previous: Reading?, next: Reading, cutElapsedMs: Long): DistanceSnapshot? {
            if (previous == null || listOf(previous, next).any {
                    it.key != "speed" || it.unit != "km/h" || !it.value.isFinite() ||
                        it.value !in 0.0..300.0 || it.elapsedMs < 0
                }) return null
            val gapMs = next.elapsedMs - previous.elapsedMs
            if (gapMs !in 1L..5000L || cutElapsedMs !in previous.elapsedMs..next.elapsedMs) return null
            val prefixMs = cutElapsedMs - previous.elapsedMs
            val speedAtCut = previous.value + (next.value - previous.value) * prefixMs.toDouble() / gapMs
            return DistanceSnapshot(
                (previous.value + speedAtCut) * 0.5 * prefixMs / 3_600_000.0,
                prefixMs / 1000.0,
            )
        }
    }
}

data class ConsumptionDistance(val distanceKm: Double, val coveredSeconds: Double, val source: String)

object DistanceForConsumption {
    /** Sources are independent: summing GPS and ECU would count overlapping road twice. */
    fun pick(
        ecu: DistanceSnapshot?, gpsDistanceKm: Double?, gpsCoveredSeconds: Double?, durationSeconds: Double?,
    ): ConsumptionDistance? {
        if (durationSeconds == null || !durationSeconds.isFinite() || durationSeconds <= 0) return null
        fun candidate(km: Double?, seconds: Double?, source: String): ConsumptionDistance? {
            if (km == null || seconds == null || !km.isFinite() || km < 0 ||
                !seconds.isFinite() || seconds < 0 || seconds > durationSeconds + EPSILON ||
                seconds / durationSeconds + EPSILON < 0.98) return null
            return ConsumptionDistance(km, seconds, source)
        }
        return candidate(ecu?.distanceKm, ecu?.coveredSeconds, "ECU")
            ?: candidate(gpsDistanceKm, gpsCoveredSeconds, "GPS")
    }

    private const val EPSILON = 0.000000001
}
