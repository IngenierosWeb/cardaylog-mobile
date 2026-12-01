package com.ingenierosweb.jumper.application

import kotlinx.coroutines.withTimeoutOrNull

class ExchangeTimeoutException(message: String) : Exception(message)

/** A transport deadline is a failed exchange; cancellation of its owner still propagates. */
object ExchangeDeadline {
    suspend fun <T : Any> run(timeoutMs: Long, message: String, block: suspend () -> T): T =
        withTimeoutOrNull(timeoutMs) { block() } ?: throw ExchangeTimeoutException(message)
}
