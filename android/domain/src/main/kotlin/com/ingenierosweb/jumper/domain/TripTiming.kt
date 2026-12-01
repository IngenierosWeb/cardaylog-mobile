package com.ingenierosweb.jumper.domain

import kotlin.math.roundToLong

enum class TripPhase { MOVING, IDLING, STOPPED, UNKNOWN }

data class TripTimingSnapshot(
    val movingSeconds: Double = 0.0,
    val idleSeconds: Double = 0.0,
    val stoppedSeconds: Double = 0.0,
    val unknownSeconds: Double = 0.0,
    val phase: TripPhase = TripPhase.UNKNOWN,
)

/** Partitions elapsed trip time. Stale evidence never carries movement across a gap. */
class TripTimingTracker(startedMs: Long, seed: TripTimingSnapshot = TripTimingSnapshot()) {
    private val evidence = MotionEvidence()
    private var movingMs = milliseconds(seed.movingSeconds)
    private var idleMs = milliseconds(seed.idleSeconds)
    private var stoppedMs = milliseconds(seed.stoppedSeconds)
    private var unknownMs = milliseconds(seed.unknownSeconds)
    private var cursorMs = startedMs + movingMs + idleMs + stoppedMs + unknownMs
    private var currentPhase = TripPhase.UNKNOWN
    private var stoppedSinceMs: Long? = null

    val snapshot: TripTimingSnapshot
        get() = TripTimingSnapshot(movingMs / 1000.0, idleMs / 1000.0, stoppedMs / 1000.0,
            unknownMs / 1000.0, evidence.phase(cursorMs))

    fun recordReading(reading: Reading, nowMs: Long = reading.elapsedMs) {
        if (nowMs < cursorMs) return
        tick(nowMs)
        evidence.recordReading(reading, nowMs)
        refreshPhase(nowMs)
    }

    fun recordGps(sample: GpsSample, receivedAtMs: Long = sample.elapsedMs) {
        if (receivedAtMs < cursorMs) return
        tick(receivedAtMs)
        evidence.recordGps(sample, receivedAtMs)
        refreshPhase(receivedAtMs)
    }

    fun tick(nowMs: Long) {
        while (cursorMs < nowMs) {
            refreshPhase(cursorMs)
            val until = minOf(nowMs, evidence.nextExpiry(cursorMs) ?: nowMs)
            val elapsed = until - cursorMs
            when (evidence.phase(cursorMs)) {
                TripPhase.MOVING -> movingMs += elapsed
                TripPhase.IDLING -> idleMs += elapsed
                TripPhase.STOPPED -> stoppedMs += elapsed
                TripPhase.UNKNOWN -> unknownMs += elapsed
            }
            cursorMs = until
            refreshPhase(cursorMs)
        }
    }

    fun shouldFinishAfterLongStop(nowMs: Long, minimumStoppedMs: Long = 1_800_000): Boolean {
        require(minimumStoppedMs > 0)
        tick(nowMs)
        return currentPhase == TripPhase.STOPPED && stoppedSinceMs?.let { nowMs - it >= minimumStoppedMs } == true
    }

    private fun refreshPhase(nowMs: Long) {
        val phase = evidence.phase(nowMs)
        if (phase == TripPhase.STOPPED && currentPhase != TripPhase.STOPPED) stoppedSinceMs = nowMs
        else if (phase != TripPhase.STOPPED) stoppedSinceMs = null
        currentPhase = phase
    }

    private fun milliseconds(seconds: Double): Long =
        if (seconds.isFinite() && seconds >= 0) (seconds * 1000).roundToLong() else 0
}

/** Starts only after engine plus repeated, reliable motion; idling alone leaves the trip armed. */
class AutoTripDetector {
    private val evidence = MotionEvidence()
    private var cursorMs = Long.MIN_VALUE
    private var candidateSinceMs: Long? = null

    fun recordReading(reading: Reading, nowMs: Long = reading.elapsedMs): Boolean {
        if (nowMs < cursorMs) return false
        tick(nowMs)
        evidence.recordReading(reading, nowMs)
        return evaluate(nowMs)
    }

    fun recordGps(sample: GpsSample, receivedAtMs: Long = sample.elapsedMs): Boolean {
        if (receivedAtMs < cursorMs) return false
        tick(receivedAtMs)
        evidence.recordGps(sample, receivedAtMs)
        return evaluate(receivedAtMs)
    }

    fun tick(nowMs: Long): Boolean {
        if (nowMs < cursorMs) return false
        cursorMs = nowMs
        return evaluate(nowMs)
    }

    private fun evaluate(nowMs: Long): Boolean {
        val movement = evidence.automaticSpeed(nowMs)
        if (evidence.rpm(nowMs)?.value?.let { it > 400 } != true || movement?.value?.let { it >= 3 } != true) {
            candidateSinceMs = null
            return false
        }
        val since = candidateSinceMs ?: nowMs.also { candidateSinceMs = it }
        return nowMs - since >= 3000 && movement.elapsedMs - since >= 3000
    }
}

private data class TimedValue(val value: Double, val elapsedMs: Long) {
    fun fresh(nowMs: Long): Boolean = nowMs >= elapsedMs && nowMs - elapsedMs < 10_000
}

/** Fresh GPS has priority for timing, but automatic start requires speed from the vehicle. */
private class MotionEvidence {
    private var engine: TimedValue? = null
    private var ecuSpeed: TimedValue? = null
    private var gpsSpeed: TimedValue? = null
    private var lastGpsMs = Long.MIN_VALUE

    fun rpm(nowMs: Long): TimedValue? = engine?.takeIf { it.fresh(nowMs) }
    fun speed(nowMs: Long): TimedValue? = gpsSpeed?.takeIf { it.fresh(nowMs) }
        ?: ecuSpeed?.takeIf { it.fresh(nowMs) }
    fun automaticSpeed(nowMs: Long): TimedValue? = ecuSpeed?.takeIf { it.fresh(nowMs) }

    fun recordReading(reading: Reading, nowMs: Long) {
        if (!reading.value.isFinite() || reading.value < 0 || reading.elapsedMs > nowMs ||
            nowMs - reading.elapsedMs >= 10_000) return
        val value = TimedValue(reading.value, reading.elapsedMs)
        when (reading.key) {
            "rpm" -> if (reading.elapsedMs >= (engine?.elapsedMs ?: Long.MIN_VALUE)) engine = value
            "speed" -> if (reading.elapsedMs >= (ecuSpeed?.elapsedMs ?: Long.MIN_VALUE)) ecuSpeed = value
        }
    }

    fun recordGps(sample: GpsSample, nowMs: Long) {
        if (sample.elapsedMs < lastGpsMs || sample.elapsedMs > nowMs) return
        lastGpsMs = sample.elapsedMs
        val value = sample.speedKmh
        val accuracy = sample.accuracyM
        val speedAccuracy = sample.speedAccuracyMs
        val quality = value != null && value.isFinite() && value >= 0 && accuracy != null && accuracy.isFinite() &&
            accuracy in 0.0..30.0 && (speedAccuracy == null || speedAccuracy.isFinite() && speedAccuracy in 0.0..3.0)
        gpsSpeed = if (quality && nowMs - sample.elapsedMs < 10_000) TimedValue(value!!, sample.elapsedMs) else null
    }

    fun phase(nowMs: Long): TripPhase {
        val speed = speed(nowMs)?.value
        val rpm = rpm(nowMs)?.value
        return when {
            speed != null && speed >= 3 -> if (gpsSpeed?.fresh(nowMs) == true &&
                rpm?.let { it > 0 } != true && ecuSpeed?.takeIf { it.fresh(nowMs) }?.value?.let { it >= 3 } != true)
                TripPhase.UNKNOWN else TripPhase.MOVING
            speed != null && rpm != null && rpm > 0 -> TripPhase.IDLING
            rpm == 0.0 -> TripPhase.STOPPED
            else -> TripPhase.UNKNOWN
        }
    }

    fun nextExpiry(afterMs: Long): Long? = listOfNotNull(engine, ecuSpeed, gpsSpeed)
        .map { it.elapsedMs + 10_000 }.filter { it > afterMs }.minOrNull()
}
