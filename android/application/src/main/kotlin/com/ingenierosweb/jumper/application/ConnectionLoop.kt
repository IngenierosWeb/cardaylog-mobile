package com.ingenierosweb.jumper.application

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Owns one connection task, including its cancellation cleanup. */
class ConnectionLoop(private val scope: CoroutineScope) {
    private val mutex = Mutex()
    private var job: Job? = null

    suspend fun startIfIdle(block: suspend CoroutineScope.() -> Unit): Boolean = mutex.withLock {
        // A cancelled task can still own the transport while its finally block runs.
        if (job?.isCompleted == false) return@withLock false
        scope.coroutineContext.ensureActive()
        val next = scope.launch(start = CoroutineStart.LAZY, block = block)
        job = next
        next.start()
        true
    }

    /** Called by the task's owner, outside the connection task itself. */
    suspend fun stop() = mutex.withLock {
        job?.cancelAndJoin()
        job = null
    }
}
