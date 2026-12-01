package com.ingenierosweb.jumper.application

/** A physical link loss, independent of GPS availability and ECU identification retries. */
data class TripDisconnection(val elapsedMs: Long, val wallTimeMs: Long) {
    fun expired(nowMs: Long): Boolean = nowMs >= elapsedMs && nowMs - elapsedMs >= TIMEOUT_MS
    fun canResume(nowMs: Long, sameBoot: Boolean = true): Boolean =
        sameBoot && nowMs >= elapsedMs && !expired(nowMs)
    fun recordingTime(nowMs: Long): Long = minOf(nowMs, elapsedMs)

    companion object { const val TIMEOUT_MS = 300_000L }
}
