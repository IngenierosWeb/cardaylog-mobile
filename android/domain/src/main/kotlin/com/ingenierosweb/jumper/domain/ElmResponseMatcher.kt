package com.ingenierosweb.jumper.domain

import java.util.Locale

/** Correlates complete ELM prompts with the read-only request that is currently in flight. */
object ElmResponseMatcher {
    private val adapterBanner = Regex("(?:ELM327\\b|STN[0-9]+\\b|OPENDIAG\\b).*")
    private val adapterDescription = Regex("(?:OBDII TO RS232 INTERPRETER|ELM327\\b.*|STN[0-9]+\\b.*|OPENDIAG\\b.*)")
    private val adapterEcho = Regex("AT[A-Z0-9@]+")
    private val voltage = Regex("[0-9]{1,2}(?:\\.[0-9]+)?\\s*V")
    private val hexByte = Regex("[0-9A-F]{2}")
    private val whitespace = Regex("\\s+")
    private val terminalFailures = setOf(
        "?", "ERROR", "NO DATA", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR",
        "BUS INIT: ERROR", "BUS INIT: ...ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET"
    )

    fun matches(command: String, response: String): Boolean {
        if (!EngineProtocol.isAllowed(command)) return false
        val lines = lines(response)
        // A reset banner can arrive late after a cancelled initialization. Its explicit echo
        // must never satisfy a later ATI/ATE0 request merely because it contains a banner/OK.
        if (lines.any { adapterEcho.matches(it) && it != command }) return false
        if (lines.any { it in terminalFailures }) return true
        return when (command) {
            "ATI", "ATZ" -> lines.any(adapterBanner::matches)
            "AT@1" -> lines.any(adapterDescription::matches)
            "ATRV" -> lines.any(voltage::matches)
            "1081" -> isEngineSessionReady(response) || payloads(response).any { negativeFor(it, 0x10) }
            "3E" -> payloads(response).any { it.firstOrNull() == 0x7e || negativeFor(it, 0x3e) }
            else -> if (command.startsWith("AT")) "OK" in lines else matchesRead(command, response)
        }
    }

    fun isEngineSessionReady(response: String): Boolean =
        payloads(response).any { it == listOf(0x50, 0x81) }

    private fun matchesRead(command: String, response: String): Boolean {
        val normalized = when {
            command in EngineProtocol.commands -> command
            command.endsWith("1") && command.dropLast(1) in EngineProtocol.commands -> command.dropLast(1)
            else -> return false
        }
        val pid = normalized.takeLast(2).toInt(16)
        return payloads(response).any { payload ->
            (payload.size >= 3 && payload[0] == 0x61 && payload[1] == pid) || negativeFor(payload, 0x21)
        }
    }

    private fun negativeFor(payload: List<Int>, service: Int): Boolean =
        payload.size == 3 && payload[0] == 0x7f && payload[1] == service

    private fun lines(response: String): List<String> = response.replace('>', '\n')
        .split('\r', '\n').map { it.trim().uppercase(Locale.ROOT) }.filter { it.isNotEmpty() }

    private fun payloads(response: String): Sequence<List<Int>> = lines(response).asSequence().mapNotNull { line ->
        val tokens = line.split(whitespace)
        if (tokens.size < 5 || tokens.any { !hexByte.matches(it) }) return@mapNotNull null
        val bytes = tokens.map { it.toInt(16) }
        val payloadLength = bytes[0] and 0x3f
        if (bytes[0] and 0xc0 != 0x80 || bytes[1] != 0xf1 || bytes[2] != 0x10 ||
            payloadLength < 1 || bytes.size != payloadLength + 4 ||
            (bytes.dropLast(1).sum() and 255) != bytes.last()) null
        else bytes.subList(3, bytes.lastIndex)
    }
}
