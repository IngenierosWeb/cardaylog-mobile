package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.VinIdentity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class VinStillPending(val result: VinReadResult, val attempts: Int) : Exception("VIN pendiente tras $attempts comprobaciones")

/** A missing identity is a waiting state, never permission to use the selected vehicle. */
class AwaitVehicleVin {
    suspend fun execute(
        read: suspend () -> VinReadResult,
        onPending: (VinReadResult, Int) -> Unit,
        wait: suspend () -> Unit,
        maxAttempts: Int? = null,
        shouldRelease: () -> Boolean = { false },
    ): VinReadResult {
        require(maxAttempts == null || maxAttempts > 0) { "El límite de comprobaciones debe ser positivo" }
        var attempt = 0
        var pendingResult: VinReadResult? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            pendingResult?.let { if (shouldRelease()) throw VinStillPending(it, attempt) }
            val result = read()
            val vin = result.vins.singleOrNull()?.let(VinIdentity::normalize)
            if (vin != null && result.source != null) return result.copy(vins = setOf(vin))
            onPending(result, ++attempt)
            pendingResult = result
            if (shouldRelease() || maxAttempts != null && attempt >= maxAttempts) throw VinStillPending(result, attempt)
            wait()
        }
    }
}
