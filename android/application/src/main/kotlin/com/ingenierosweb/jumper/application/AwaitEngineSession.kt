package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.EngineReadinessProtocol
import com.ingenierosweb.jumper.domain.VinAccess
import com.ingenierosweb.jumper.domain.VinReadProtocol
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class EngineSessionStatus { READY, READ_ONLY, NO_DATA, REJECTED, STOPPED }

data class EngineSessionResult(val status: EngineSessionStatus, val attempts: Int, val response: String) {
    val ready: Boolean get() = status == EngineSessionStatus.READY || status == EngineSessionStatus.READ_ONLY
}

/** Bounds each preparation cycle on the same endpoint; transport failures propagate to its owner. */
class AwaitEngineSession {
    suspend fun execute(
        exchange: suspend (String) -> String,
        onWaiting: (Int, String) -> Unit,
        keepWaiting: () -> Boolean,
        wait: suspend (Int) -> Unit,
        maxAttempts: Int = 4,
    ): EngineSessionResult {
        require(maxAttempts in 1..4) { "Engine preparation allows one to four attempts per cycle" }
        var attempts = 0
        var answer = ""
        while (attempts < maxAttempts) {
            currentCoroutineContext().ensureActive()
            if (!keepWaiting()) return EngineSessionResult(EngineSessionStatus.STOPPED, attempts, answer)
            attempts++
            answer = exchange("1081")
            currentCoroutineContext().ensureActive()
            if (!keepWaiting()) return EngineSessionResult(EngineSessionStatus.STOPPED, attempts, answer)
            if (VinReadProtocol.isEngineSessionReady(answer)) {
                return EngineSessionResult(EngineSessionStatus.READY, attempts, answer)
            }
            val rejection = VinReadProtocol.negativeResponseCode("1081", answer, VinAccess.DCU102_ENGINE)
            if (rejection != null) {
                if (rejection != 0x31) return EngineSessionResult(EngineSessionStatus.REJECTED, attempts, answer)
                // The captured ECU rejects session 81; test only its already authorized RPM read once.
                answer = exchange("21301")
                currentCoroutineContext().ensureActive()
                if (!keepWaiting()) return EngineSessionResult(EngineSessionStatus.STOPPED, attempts, answer)
                val status = if (EngineReadinessProtocol.hasCurrentRpmReading(answer))
                    EngineSessionStatus.READ_ONLY else EngineSessionStatus.REJECTED
                return EngineSessionResult(status, attempts, answer)
            }
            onWaiting(attempts, answer)
            currentCoroutineContext().ensureActive()
            if (!keepWaiting()) return EngineSessionResult(EngineSessionStatus.STOPPED, attempts, answer)
            if (attempts < maxAttempts) wait(attempts)
        }
        return EngineSessionResult(EngineSessionStatus.NO_DATA, attempts, answer)
    }
}
