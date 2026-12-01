package com.ingenierosweb.jumper.domain

data class TripRecordingSeed(
    val liters: Double = 0.0,
    val fuelCoveredSeconds: Double = 0.0,
    val injectionLiters: Double = 0.0,
    val injectionCoveredSeconds: Double = 0.0,
    val terrain: TerrainSnapshot = TerrainSnapshot(),
    val consumptionBaseline: ConsumptionCounters = ConsumptionCounters(),
    val timing: TripTimingSnapshot = TripTimingSnapshot(),
    val ecuDistance: DistanceSnapshot = DistanceSnapshot(),
)

data class TripRecordingSnapshot(
    val liters: Double,
    val fuelCoveredSeconds: Double,
    val injectionLiters: Double,
    val injectionCoveredSeconds: Double,
    val injectionFuelLph: Double?,
    val terrain: TerrainSnapshot,
    val consumptionBaseline: ConsumptionCounters,
    val consumptionSegment: ConsumptionSegment,
    val tankLevel: TankLevelSnapshot,
    val gpsSpeed: Double?,
    val gpsAccuracy: Double?,
    val gpsElapsedMs: Long,
    val stationarySinceMs: Long?,
    val readings: Map<String, Reading>,
    val durationSeconds: Long,
    val timing: TripTimingSnapshot = TripTimingSnapshot(),
    val ecuDistance: DistanceSnapshot = DistanceSnapshot(),
)

data class RecordingChange(
    val derivedReadings: List<Reading> = emptyList(),
    val fuelSplit: FuelPortion? = null,
    val cutElapsedMs: Long? = null,
)

/** Trip rules only; explicit event times and seeds keep Android and storage outside the aggregate. */
class TripRecording(
    val id: String,
    private val startedMs: Long,
    private val tankSettings: TankSettings = TankSettings(),
    private val appliedFuelFactor: Double? = null,
    seed: TripRecordingSeed = TripRecordingSeed(),
) {
    private val fuel = FuelAccumulator(seed.liters, seed.fuelCoveredSeconds)
    private var injection = InjectionFuelEstimator(seed.injectionLiters, seed.injectionCoveredSeconds)
    private var terrain = TerrainTracker(seed.terrain)
    private val ecuDistance = SpeedDistanceTracker(seed.ecuDistance)
    private var timing = TripTimingTracker(startedMs, seed.timing)
    private var disconnectedAtMs: Long? = null
    private var tank = TankLevelTracker(tankSettings)
    private var consumptionBaseline = seed.consumptionBaseline
    private var lastFuelReading: Reading? = null
    private var pendingSegmentCutMs: Long? = null
    private var pendingSpeedCutMs: Long? = null
    private var lastSpeedReading: Reading? = null
    private var lastSpeedMs: Long? = null
    private var readings: Map<String, Reading> = emptyMap()
    private var injectionFuelLph: Double? = null
    private var gpsSpeed: Double? = null
    private var gpsAccuracy: Double? = null
    private var gpsElapsedMs: Long = 0
    private var stationarySinceMs: Long? = null
    private var engineStoppedMs: Long? = null
    private var nowMs: Long = startedMs

    val snapshot: TripRecordingSnapshot
        get() = TripRecordingSnapshot(
            liters = fuel.liters,
            fuelCoveredSeconds = fuel.coveredSeconds,
            injectionLiters = injection.liters,
            injectionCoveredSeconds = injection.coveredSeconds,
            injectionFuelLph = injectionFuelLph,
            terrain = terrain.snapshot,
            consumptionBaseline = consumptionBaseline,
            consumptionSegment = SegmentConsumption.calculate(consumptionBaseline, consumptionCounters(nowMs), appliedFuelFactor != null),
            tankLevel = tank.snapshot,
            gpsSpeed = gpsSpeed,
            gpsAccuracy = gpsAccuracy,
            gpsElapsedMs = gpsElapsedMs,
            stationarySinceMs = stationarySinceMs,
            readings = readings,
            durationSeconds = ((nowMs - startedMs) / 1000).coerceAtLeast(0),
            timing = timing.snapshot,
            ecuDistance = ecuDistance.snapshot,
        )

    fun recordReading(reading: Reading, nowMs: Long = reading.elapsedMs): RecordingChange {
        if (disconnectedAtMs != null) return RecordingChange()
        this.nowMs = maxOf(this.nowMs, nowMs)
        timing.recordReading(reading, nowMs)
        readings = readings + (reading.key to reading)
        if (reading.key == "speed") {
            val before = ecuDistance.snapshot
            ecuDistance.add(reading)
            if (reading.elapsedMs >= 0 && lastSpeedMs?.let { reading.elapsedMs > it } != false) {
                pendingSpeedCutMs?.takeIf { reading.elapsedMs >= it }?.let { cut ->
                    if (ecuDistance.snapshot.coveredSeconds > before.coveredSeconds) {
                        SpeedDistanceTracker.beforeCut(lastSpeedReading, reading, cut)?.let { prefix ->
                            consumptionBaseline = consumptionBaseline.copy(
                                ecuDistanceKm = consumptionBaseline.ecuDistanceKm?.plus(prefix.distanceKm),
                                ecuCoveredSeconds = consumptionBaseline.ecuCoveredSeconds?.plus(prefix.coveredSeconds),
                            )
                        }
                    }
                    pendingSpeedCutMs = null
                }
                lastSpeedMs = reading.elapsedMs
                lastSpeedReading = reading.takeIf {
                    it.unit == "km/h" && it.value.isFinite() && it.value in 0.0..300.0
                }
            }
            observeTankMotion(nowMs)
        }
        if (reading.key == "fuel_level") {
            tank.add(TankLevelSample(reading.value, reading.elapsedMs, terrain.snapshot.distanceKm, tankSpeed(reading.elapsedMs)))
        }
        val derived = injection.add(reading)?.also { rate ->
            injectionFuelLph = rate.value
            readings = readings + (rate.key to rate)
        }
        var split: FuelPortion? = null
        var resolvedCutMs: Long? = null
        if (reading.key == "fuel") {
            val coveredBefore = fuel.coveredSeconds
            fuel.add(reading)
            if (reading.value.isFinite() && reading.value >= 0 && reading.elapsedMs >= startedMs &&
                lastFuelReading?.let { reading.elapsedMs > it.elapsedMs } != false) {
                pendingSegmentCutMs?.takeIf { reading.elapsedMs >= it }?.let { cut ->
                    resolvedCutMs = cut
                    if (fuel.coveredSeconds > coveredBefore) {
                        split = SegmentConsumption.fuelBeforeCut(lastFuelReading, reading, cut)
                        split?.let { prefix ->
                            consumptionBaseline = consumptionBaseline.copy(
                                liters = consumptionBaseline.liters + prefix.liters * (appliedFuelFactor ?: 1.0),
                                coveredSeconds = consumptionBaseline.coveredSeconds + prefix.coveredSeconds,
                            )
                        }
                    }
                    pendingSegmentCutMs = null
                }
                lastFuelReading = reading
            }
        }
        if (reading.key == "rpm") {
            if (reading.value == 0.0) {
                if (engineStoppedMs == null) engineStoppedMs = reading.elapsedMs
            } else engineStoppedMs = null
        }
        return RecordingChange(listOfNotNull(derived), split, resolvedCutMs)
    }

    fun recordGps(sample: GpsSample, receivedAtMs: Long = sample.elapsedMs) {
        if (disconnectedAtMs != null) return
        nowMs = maxOf(nowMs, receivedAtMs)
        timing.recordGps(sample, receivedAtMs)
        val speed = sample.speedKmh?.takeIf { it.isFinite() && it >= 0 }
        val quality = (sample.accuracyM ?: Double.POSITIVE_INFINITY) <= 30 &&
            (sample.speedAccuracyMs == null || sample.speedAccuracyMs <= 3)
        terrain.add(sample.copy(speedKmh = speed))
        if (quality && speed != null && speed < 3) {
            if (stationarySinceMs == null) stationarySinceMs = sample.elapsedMs
        } else stationarySinceMs = null
        gpsSpeed = if (quality) speed else null
        gpsAccuracy = sample.accuracyM
        gpsElapsedMs = sample.elapsedMs
        observeTankMotion(receivedAtMs)
    }

    fun tick(nowMs: Long) {
        if (disconnectedAtMs != null) return
        this.nowMs = maxOf(this.nowMs, nowMs)
        timing.tick(nowMs)
        observeTankMotion(nowMs)
    }

    fun resetSegment(nowMs: Long): RecordingChange {
        if (disconnectedAtMs != null) return RecordingChange()
        this.nowMs = maxOf(this.nowMs, nowMs)
        timing.tick(nowMs)
        consumptionBaseline = consumptionCounters(nowMs)
        pendingSegmentCutMs = nowMs
        pendingSpeedCutMs = nowMs
        tank = TankLevelTracker(tankSettings)
        return RecordingChange(cutElapsedMs = nowMs)
    }

    /** A refill starts a new physical tank comparison without resetting any trip counters. */
    fun restartTankComparison() {
        tank = TankLevelTracker(tankSettings)
    }

    fun breakFuelInterval() {
        fuel.breakInterval()
        lastFuelReading = null
        pendingSegmentCutMs = null
    }

    fun breakDistanceInterval() {
        ecuDistance.breakInterval()
        lastSpeedReading = null
        pendingSpeedCutMs = null
    }

    fun disconnect(nowMs: Long) {
        if (disconnectedAtMs != null) return
        tick(nowMs)
        disconnectedAtMs = nowMs
        breakFuelInterval()
        breakDistanceInterval()
    }

    /** Preserve counters but never join fuel, position or motion evidence across a disconnected gap. */
    fun resumeAfterDisconnect() {
        if (disconnectedAtMs == null) return
        timing = TripTimingTracker(startedMs, timing.snapshot)
        terrain = TerrainTracker(terrain.snapshot)
        injection = InjectionFuelEstimator(injection.liters, injection.coveredSeconds)
        disconnectedAtMs = null
    }

    /** The Android lifecycle decides whether this trip was started automatically. */
    fun shouldFinishAfterLongStop(nowMs: Long, minimumStoppedMs: Long = 1_800_000): Boolean {
        if (disconnectedAtMs != null) return false
        tick(nowMs)
        return timing.shouldFinishAfterLongStop(nowMs, minimumStoppedMs)
    }

    /** Kept for compatibility with the previous two-minute automatic-stop policy. */
    fun shouldStopAutomatically(nowMs: Long): Boolean {
        val staleEngine = nowMs - (readings["rpm"]?.elapsedMs ?: startedMs) > 120_000
        val stationaryGps = gpsSpeed?.let { it < 3 } == true && nowMs - gpsElapsedMs < 10_000 &&
            stationarySinceMs?.let { nowMs - it > 120_000 } == true
        val stoppedEngine = engineStoppedMs?.let { nowMs - it > 120_000 } == true
        return (staleEngine && stationaryGps) || stoppedEngine
    }

    private fun consumptionCounters(nowMs: Long) = ConsumptionCounters(
        fuel.liters * (appliedFuelFactor ?: 1.0), terrain.snapshot.distanceKm, fuel.coveredSeconds,
        ((nowMs - startedMs) / 1000.0).coerceAtLeast(0.0),
        ecuDistanceKm = ecuDistance.snapshot.distanceKm,
        ecuCoveredSeconds = ecuDistance.snapshot.coveredSeconds,
        gpsCoveredSeconds = terrain.snapshot.distanceCoveredSeconds,
    )

    private fun tankSpeed(nowMs: Long): Double? = listOfNotNull(
        gpsSpeed?.takeIf { nowMs - gpsElapsedMs in 0L..10_000L },
        readings["speed"]?.takeIf { nowMs - it.elapsedMs in 0L..10_000L }?.value,
    ).filter { it.isFinite() && it >= 0 }.maxOrNull()

    private fun observeTankMotion(nowMs: Long) {
        tank.observeMotion(nowMs, tankSpeed(nowMs))
    }
}
