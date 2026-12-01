package com.ingenierosweb.jumper.application

/** A long unobserved interruption closes continuity, without claiming that the engine stopped. */
object TripRecoveryPolicy {
    private const val MAX_INTERRUPTION_MS = 1_800_000L

    fun shouldArchiveUnknown(lastVehicleReadingMs: Long, nowMs: Long): Boolean =
        lastVehicleReadingMs >= 0 && nowMs >= lastVehicleReadingMs &&
            nowMs - lastVehicleReadingMs >= MAX_INTERRUPTION_MS

    fun canResume(startedMs: Long, durationSeconds: Long, nowMs: Long): Boolean {
        if (startedMs < 0 || durationSeconds < 0 || nowMs < startedMs) return false
        val elapsedSinceStart = nowMs - startedMs
        if (durationSeconds > elapsedSinceStart / 1000) return false
        val interruptionMs = elapsedSinceStart - durationSeconds * 1000
        return interruptionMs < MAX_INTERRUPTION_MS
    }
}
