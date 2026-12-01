package com.ingenierosweb.jumper.application

/** Wall-clock scheduling only; source bytes and ACKs remain in the durable archive engine. */
class ArchiveDispatchPolicy {
    private var nextAttemptMs = 0L
    private var failures = 0
    private var waitingForNetwork = false
    @Synchronized fun ready(nowMs: Long) = !waitingForNetwork && nowMs >= nextAttemptMs
    @Synchronized fun delayUntilReady(nowMs: Long) = if (waitingForNetwork) Long.MAX_VALUE else (nextAttemptMs - nowMs).coerceAtLeast(0)
    @Synchronized fun changed() { if (failures == 0 && !waitingForNetwork) nextAttemptMs = 0 }
    @Synchronized fun networkRecovered() { nextAttemptMs = 0; failures = 0; waitingForNetwork = false }
    @Synchronized fun deferredForNetwork() { waitingForNetwork = true }
    @Synchronized fun succeeded(nowMs: Long, complete: Boolean) {
        failures = 0
        waitingForNetwork = false
        nextAttemptMs = nowMs + if (complete) 60_000 else 0
    }
    @Synchronized fun failed(nowMs: Long) {
        failures = (failures + 1).coerceAtMost(6)
        nextAttemptMs = nowMs + minOf(120_000L, 2000L shl failures)
    }
}
