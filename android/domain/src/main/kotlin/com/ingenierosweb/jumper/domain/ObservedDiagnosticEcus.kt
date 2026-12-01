package com.ingenierosweb.jumper.domain

/** Accept only positive responses to the current standard query with a physical transport header. */
class ObservedDiagnosticEcus {
    private val sources = mutableSetOf<String>()
    private var protocol: ObdProtocol? = null
    fun select(value: ObdProtocol?) { protocol = value; sources.clear() }
    fun snapshot(): Set<String> = sources.toSet()

    fun record(command: String, response: String) {
        val bus = protocol ?: return
        val allowed = StandardObdProtocol.isAllowed(command) || ObdDataProtocol.isAllowed(command) ||
            EcuIdentificationProtocol.isAllowed(command, VehicleProfile.STANDARD) ||
            UdsEcuIdentityProtocol.isAllowed(command) || VinReadProtocol.isAllowed(command, VinAccess.STANDARD)
        if (!allowed || command.startsWith("AT") || !command.matches(Regex("(?:[0-9A-F]{2}){1,3}"))) return
        val request = command.chunked(2).map { it.toInt(16) }
        val prefix = listOf(request.first() + 0x40) + request.drop(1)
        val lines = response.replace('>', '\n').lineSequence().map(String::trim)
            .filter { it.isNotEmpty() && it != command && it !in setOf("SEARCHING...", "BUS INIT: OK") }.toList()
        if (lines.any { !it.matches(Regex("[0-9A-Fa-f :]+")) }) return
        val parsed = StandardObdFrames.parse(lines.joinToString("\r"))
        if (parsed.incomplete) return
        for (frame in parsed.messages) {
            val physical = when (bus) {
                ObdProtocol.CAN11_500, ObdProtocol.CAN11_250 -> frame.can && frame.ecu.matches(Regex("[0-9A-F]{3}"))
                ObdProtocol.CAN29_500, ObdProtocol.CAN29_250 -> frame.can && frame.ecu.matches(Regex("18DAF1[0-9A-F]{2}"))
                ObdProtocol.KWP_FAST, ObdProtocol.KWP_SLOW -> !frame.can && frame.ecu.matches(Regex("[0-9A-F]{2}"))
                else -> false
            }
            if (physical && frame.bytes.size > prefix.size && frame.bytes.take(prefix.size) == prefix) sources += frame.ecu
        }
    }
}
