package com.ingenierosweb.jumper.application

/** Android starts are requested only from a visible interface. Sticky recreation is checked separately. */
class ArchiveForegroundPolicy(paused: Boolean = false, blocked: Boolean = false) {
    private var interfaces = 0
    private var running = false
    private var paused = paused
    private var blocked = blocked
    @Synchronized fun interfaceStarted() { interfaces++ }
    @Synchronized fun interfaceStopped() { interfaces = (interfaces - 1).coerceAtLeast(0) }
    @Synchronized fun shouldStart(enabled: Boolean, realPending: Boolean, verifiedCompanionOpportunity: Boolean = false) =
        (interfaces > 0 || verifiedCompanionOpportunity) && enabled && realPending && !paused && !blocked && !running
    @Synchronized fun stickyAllowed(enabled: Boolean) = enabled && !paused && !blocked
    @Synchronized fun started() { running = true }
    @Synchronized fun stopped() { running = false }
    @Synchronized fun pause() { paused = true }
    @Synchronized fun blockForeground() { blocked = true }
    @Synchronized fun resumeExplicitly() { paused = false; blocked = false }
    @Synchronized fun automaticAllowed() = !paused
    @Synchronized fun isRunning() = running
    companion object {
        fun isOperationalSource(path: String): Boolean = path in setOf(
            "runtime-context-latest.json", "debug-collector-status-latest.json", "archive-progress-latest.json",
            "upload-lifecycle-latest.json", "running.json")
    }
}

/** Acquired after the serial owner gets its turn; never while waiting for the queue or for internet. */
interface ArchiveTransferLease {
    fun acquire()
    fun release()
}
