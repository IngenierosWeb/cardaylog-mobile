package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.Reading
import kotlinx.coroutines.CompletableDeferred

data class RemoteParameterOutcome(val status: String, val values: Map<String, RemoteValue?>,
    val missingStatus: String = "TIMEOUT", val error: String? = null)

/** Consumed by the trip actor. No transport, header or protocol operation can be represented here. */
class RemoteQueryGateway {
    private data class Query(val token: RemoteSessionToken, val parameters: List<String>, val maxAgeMs: Long,
        val submittedMs: Long, val deadlineMs: Long, val result: CompletableDeferred<RemoteParameterOutcome>)
    private val pending = ArrayDeque<Query>()

    @Synchronized fun submit(token: RemoteSessionToken, parameters: List<String>, maxAgeMs: Long,
        nowMs: Long, deadlineMs: Long): CompletableDeferred<RemoteParameterOutcome> {
        val result = CompletableDeferred<RemoteParameterOutcome>()
        if (pending.size >= 16 || parameters.isEmpty() || parameters.size > 16 || parameters.toSet().size != parameters.size ||
            parameters.any { it !in RemoteParameters.catalog } || maxAgeMs !in 0..60_000) {
            result.complete(RemoteParameterOutcome("rejected", emptyMap(), error = "INVALID_OR_FULL_QUEUE"))
        } else pending.add(Query(token, parameters, maxAgeMs, nowMs, deadlineMs, result))
        return result
    }

    @Synchronized fun pump(token: RemoteSessionToken?, readings: Map<String, Reading>, nowMs: Long) {
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            val query = iterator.next()
            val outcome = if (token != query.token) RemoteParameterOutcome("failed", emptyMap(), error = "LINK_OR_IDENTITY_CHANGED")
            else {
                val values = query.parameters.associateWith { parameter ->
                    val reading = readings[RemoteParameters.catalog.getValue(parameter).key]
                    if (reading?.elapsedMs?.let { it > query.deadlineMs } == true ||
                        query.maxAgeMs == 0L && reading?.elapsedMs?.let { it <= query.submittedMs } != false) null
                    else RemoteParameters.select(parameter, reading, nowMs, if (query.maxAgeMs == 0L) 1000 else query.maxAgeMs)
                }
                when {
                    nowMs >= query.deadlineMs -> RemoteParameterOutcome("partial", values)
                    values.values.all { it != null } -> RemoteParameterOutcome("succeeded", values)
                    else -> null
                }
            }
            if (query.result.isCancelled || outcome != null) {
                if (outcome != null) query.result.complete(outcome)
                iterator.remove()
            }
        }
    }

    @Synchronized fun cancelAll() {
        pending.forEach { it.result.complete(RemoteParameterOutcome("cancelled", emptyMap(), error = "LOCAL_CANCEL")) }
        pending.clear()
    }
}
