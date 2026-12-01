package com.ingenierosweb.jumper.application

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

enum class ArchiveBatchOutcome { COMPLETE, PARTIAL, DEFERRED }

/** A terminal marker is itself queued work: publish once, then require another complete ACK pass. */
class ArchiveCompletionGate {
    private var published = false
    suspend fun confirmed(outcome: ArchiveBatchOutcome, publish: suspend () -> Unit): Boolean {
        if (outcome != ArchiveBatchOutcome.COMPLETE) return false
        if (!published) { publish(); published = true; return false }
        return true
    }
}

/** Keep successful partial batches in the same OS job; only defer failures or an exhausted window. */
class ArchiveJobRunner(
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val windowMs: Long = 240_000,
    private val pause: suspend () -> Unit = { delay(250) },
) {
    init { require(windowMs > 0) }
    suspend fun run(beforeFinish: (suspend () -> Unit)? = null, batch: suspend (Long) -> ArchiveBatchOutcome): Boolean {
        val deadline = elapsedMs() + windowMs
        val completion = beforeFinish?.let { ArchiveCompletionGate() }
        while (true) {
            currentCoroutineContext().ensureActive()
            val remaining = deadline - elapsedMs()
            if (remaining <= 0) return true
            when (batch(minOf(60_000, remaining))) {
                ArchiveBatchOutcome.COMPLETE -> {
                    if (completion == null || completion.confirmed(ArchiveBatchOutcome.COMPLETE, requireNotNull(beforeFinish))) return false
                    pause()
                }
                ArchiveBatchOutcome.DEFERRED -> return true
                ArchiveBatchOutcome.PARTIAL -> pause()
            }
        }
    }
}
