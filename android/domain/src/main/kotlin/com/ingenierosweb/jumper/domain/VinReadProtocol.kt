package com.ingenierosweb.jumper.domain

import java.util.Locale

enum class VinAccess { STANDARD, CAN_PHYSICAL, KWP_PHYSICAL }
enum class VinSource { STANDARD_OBD, UDS_F190, KWP_IDENTIFICATION, PRIVATE_PROFILE }

object VinReadProtocol {
    private fun normalize(value: String) = value.uppercase(Locale.ROOT).replace(Regex("\\s+"), "")
    private val configurations = ObdProtocol.entries.filter { it != ObdProtocol.AUTO }.flatMap { StandardObdProtocol.initialization(it) }.toSet()
    private val failures = setOf("?", "ERROR", "NO DATA", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT: ERROR", "BUS INIT: ...ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET")
    fun isAllowed(command: String, access: VinAccess): Boolean {
        val c = normalize(command)
        if (c in configurations) return true
        return when (access) {
            VinAccess.CAN_PHYSICAL -> c in setOf("0902", "22F190") || c.matches(Regex("ATSH7E[0-7]|ATSH18DA(?!(?:F1|FF)F1)[0-9A-F]{2}F1"))
            VinAccess.KWP_PHYSICAL -> c in setOf("1A90", "22F190") || c.matches(Regex("ATSH81(?!(?:F1|FF)F1)[0-9A-F]{2}F1"))
            VinAccess.STANDARD -> c in setOf("0902", "0100", "22F190", "1A90")
        }
    }
    fun matches(command: String, response: String, access: VinAccess): Boolean {
        val c = normalize(command)
        if (!isAllowed(c, access)) return false
        if (c in setOf("0902", "0100")) return StandardObdProtocol.matches(c, response)
        val lines = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.any { it.startsWith("AT") && normalize(it) != c }) return false
        if (lines.any { it in failures }) return true
        if (c.startsWith("AT")) return if (c == "ATZ") lines.any { it.matches(Regex("(?:ELM327\\b|STN[0-9]+\\b|OPENDIAG\\b).*")) } else "OK" in lines
        val parsed = StandardObdFrames.parse(response)
        if (parsed.incomplete) return false
        return parsed.messages.any { message ->
            val b = message.bytes
            (b.size == 3 && b[0] == 0x7F && b[1] == c.take(2).toInt(16)) || when (c) {
                "1A90" -> b.take(2) == listOf(0x5A, 0x90)
                "22F190" -> b.take(3) == listOf(0x62, 0xF1, 0x90)
                else -> false
            }
        }
    }
    fun negativeResponseCode(command: String, response: String, access: VinAccess): Int? {
        val c = normalize(command)
        if (!isAllowed(c, access) || c.startsWith("AT")) return null
        if (response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').any { it.trim() in failures }) return null
        val parsed = StandardObdFrames.parse(response)
        if (parsed.incomplete || parsed.messages.size != 1) return null
        val bytes = parsed.messages.single().bytes
        return bytes.takeIf { it.size == 3 && it[0] == 0x7F && it[1] == c.take(2).toIntOrNull(16) }?.get(2)
    }
    fun vins(command: String, response: String, access: VinAccess, expectedEcu: String? = null): Set<String> {
        val c = normalize(command)
        if (!isAllowed(c, access)) return emptySet()
        if (c == "0902") return StandardObdProtocol.vins(response, expectedEcu)
        val prefix = when (c) { "1A90" -> listOf(0x5A, 0x90); "22F190" -> listOf(0x62, 0xF1, 0x90); else -> return emptySet() }
        val parsed = StandardObdFrames.parse(response)
        if (parsed.incomplete || response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').any { it.trim() in failures }) return emptySet()
        return parsed.messages.filter { expectedEcu == null || it.ecu == expectedEcu }.mapNotNull { message ->
            val b = message.bytes
            if (b.size != prefix.size + 17 || b.take(prefix.size) != prefix) null
            else VinIdentity.normalize(b.drop(prefix.size).map { it.toChar() }.joinToString(""))
        }.toSet()
    }
    fun physicalCanTargets(protocol: ObdProtocol, responses: List<String>): Map<String, String> {
        val targets = linkedMapOf<String, String>()
        for (response in responses) {
            val parsed = StandardObdFrames.parse(response)
            if (parsed.incomplete) continue
            for (message in parsed.messages.filter { it.can }) {
                val ecu = message.ecu
                val header = when (protocol) {
                    ObdProtocol.CAN11_500, ObdProtocol.CAN11_250 ->
                        ecu.takeIf { it.matches(Regex("7E[8-F]")) }?.toInt(16)?.minus(8)?.let { "ATSH%03X".format(it) }
                    ObdProtocol.CAN29_500, ObdProtocol.CAN29_250 ->
                        ecu.takeIf { it.matches(Regex("18DAF1[0-9A-F]{2}")) && it.takeLast(2) !in setOf("F1", "FF") }
                            ?.takeLast(2)?.let { "ATSH18DA${it}F1" }
                    else -> null
                }
                if (header != null) targets[ecu] = header
            }
        }
        return targets
    }
    fun physicalKwpTargets(protocol: ObdProtocol, responses: List<String>): Map<String, String> {
        if (protocol !in setOf(ObdProtocol.KWP_FAST, ObdProtocol.KWP_SLOW)) return emptyMap()
        val targets = linkedMapOf<String, String>()
        for (response in responses) {
            val parsed = StandardObdFrames.parse(response)
            if (parsed.incomplete) continue
            for (message in parsed.messages.filter { !it.can }) {
                val ecu = message.ecu
                if (ecu.matches(Regex("[0-9A-F]{2}")) && ecu !in setOf("F1", "FF")) targets[ecu] = "ATSH81${ecu}F1"
            }
        }
        return targets
    }
    fun hasEcuResponse(response: String): Boolean {
        if (hasTerminalFailure(response)) return false
        val parsed = StandardObdFrames.parse(response)
        return !parsed.incomplete && parsed.messages.isNotEmpty()
    }
    private fun hasTerminalFailure(response: String) = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').any { it.trim() in failures }
}
