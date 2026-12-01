package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.FuelMethod

/** One serial poll owner; discovery never changes protocol during live recording. */
class FuelPollingPlan(commands: List<String>, preferred: FuelMethod? = null) {
    private val fast = when (preferred) {
        FuelMethod.MAP -> listOf("010C", "010B", "015E", "0110", "010D")
        FuelMethod.MAF -> listOf("0110", "015E", "010C", "010B", "010D")
        else -> listOf("015E", "010C", "010B", "0110", "010D")
    }.filter { it in commands }
    private val slow = commands.filter { it !in fast && it != "010F" }
    private val intake = "010F" in commands
    private var nextSlowMs = 0L
    fun due(nowMs: Long): List<String> {
        val includeSlow = nowMs >= nextSlowMs
        if (includeSlow) nextSlowMs = nowMs + 10_000
        return (if (includeSlow && intake) listOf("010F") else emptyList()) + fast +
            if (includeSlow) slow else emptyList()
    }
}
