package com.ingenierosweb.jumper.application

/** A retry is never activity. Only a user action, a new presence session or a real
 * vehicle/energy reading may replace this anchor. A reboot cannot renew it. */
data class ObservationWindow(val elapsedMs: Long, val epochMs: Long, val boot: Int) {
    fun remainingMs(nowElapsed: Long, nowEpoch: Long, currentBoot: Int): Long {
        val age = if (boot == currentBoot) nowElapsed - elapsedMs else nowEpoch - epochMs
        return if (age < 0) 0 else (MAX_IDLE_MS - age).coerceAtLeast(0)
    }
    fun open(nowElapsed: Long, nowEpoch: Long, currentBoot: Int): Boolean = remainingMs(nowElapsed, nowEpoch, currentBoot) > 0
    companion object { const val MAX_IDLE_MS = 10 * 60 * 1000L }
}

object AppWorkPolicy {
    fun continuous(visible: Boolean, vehicleSession: Boolean, recording: Boolean,
        readingFaults: Boolean, liveEnergy: Boolean = false): Boolean =
        visible || vehicleSession || recording || readingFaults || liveEnergy
}
