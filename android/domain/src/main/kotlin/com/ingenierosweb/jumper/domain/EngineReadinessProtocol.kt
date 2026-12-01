package com.ingenierosweb.jumper.domain

import java.util.Locale

/** A single current physical RPM reply may prove read access after session NRC 31. */
object EngineReadinessProtocol {
    fun hasCurrentRpmReading(response: String): Boolean {
        val lines = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n')
            .map { it.trim() }.filter { it.isNotEmpty() }
            .filterNot { it == "21301" || it == "BUS INIT: OK" || it == "BUS INIT: ...OK" }
        val frame = lines.singleOrNull()?.replace(Regex("\\s+"), "") ?: return false
        if (!frame.matches(Regex("84F1106130[0-9A-F]{6}"))) return false
        val reading = EngineProtocol.decode("21301", frame.chunked(2).joinToString(" "), 0) ?: return false
        return reading.key == "rpm" && reading.value.isFinite() && reading.value >= 0.0
    }
}
