package com.ingenierosweb.jumper.domain

import java.util.Locale

enum class VinAccess { STANDARD, DCU102_ENGINE, NBC_X250, CAN_PHYSICAL, KWP_PHYSICAL }
enum class VinSource { STANDARD_OBD, UDS_F190, KWP_IDENTIFICATION, NBC_X250 }

/** Read-only identification requests and the narrowly scoped X250 transport. */
object VinReadProtocol {
    val nbcInitialization = listOf("ATPC", "ATPB810A", "ATSPB", "ATSH7B0", "ATCEA04", "ATCRA7C0")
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
            VinAccess.DCU102_ENGINE -> c in setOf("22F190", "1A90", "1A91", "2191", "1081", "ATSH8110F1")
            VinAccess.NBC_X250 -> c in nbcInitialization || c in setOf("1081", "2190")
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
        val parsed = messages(response, access)
        if (parsed.incomplete) return false
        return parsed.messages.any { message ->
            val b = message.bytes
            (b.size == 3 && b[0] == 0x7F && b[1] == c.take(2).toInt(16)) || when (c) {
                "1081" -> b.take(2) == listOf(0x50, 0x81)
                "1A91" -> !message.can && message.ecu == "10" && b.take(2) == listOf(0x5A, 0x91)
                "2191" -> !message.can && message.ecu == "10" && b.take(2) == listOf(0x61, 0x91)
                "1A90" -> b.take(2) == listOf(0x5A, 0x90)
                "22F190" -> b.take(3) == listOf(0x62, 0xF1, 0x90)
                "2190" -> b.take(2) == listOf(0x61, 0x90)
                else -> false
            }
        }
    }
    fun negativeResponseCode(command: String, response: String, access: VinAccess): Int? {
        val c = normalize(command)
        if (!isAllowed(c, access) || c.startsWith("AT")) return null
        if (response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').any { it.trim() in failures }) return null
        val parsed = messages(response, access)
        if (parsed.incomplete || parsed.messages.size != 1) return null
        val bytes = parsed.messages.single().bytes
        return bytes.takeIf { it.size == 3 && it[0] == 0x7F && it[1] == c.take(2).toIntOrNull(16) }?.get(2)
    }
    fun vins(command: String, response: String, access: VinAccess, expectedEcu: String? = null): Set<String> {
        val c = normalize(command)
        if (!isAllowed(c, access)) return emptySet()
        if (c == "0902") return StandardObdProtocol.vins(response, expectedEcu)
        val prefix = when (c) { "1A90" -> listOf(0x5A, 0x90); "22F190" -> listOf(0x62, 0xF1, 0x90); "2190" -> listOf(0x61, 0x90); else -> return emptySet() }
        val parsed = messages(response, access)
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
    fun engineReference(response: String, command: String = "1A91"): String? {
        val prefix = when (normalize(command)) {
            "1A91" -> listOf(0x5A, 0x91)
            "2191" -> listOf(0x61, 0x91)
            else -> return null
        }
        if (hasTerminalFailure(response)) return null
        val physical = physicalFrames(response)
        if (physical.incomplete) return null
        val bytes = physical.messages.singleOrNull()?.bytes ?: return null
        if (bytes.take(2) != prefix) return null
        return bytes.drop(2).map { it.toChar() }.joinToString("").trim().takeIf { it.matches(Regex("[0-9]+")) }
    }
    fun hasEcuResponse(response: String): Boolean {
        if (hasTerminalFailure(response)) return false
        val parsed = StandardObdFrames.parse(response)
        return !parsed.incomplete && parsed.messages.isNotEmpty()
    }
    fun isEngineSessionReady(response: String): Boolean {
        if (hasTerminalFailure(response)) return false
        val physical = physicalFrames(response)
        return !physical.incomplete && physical.messages.singleOrNull()?.bytes?.take(2) == listOf(0x50, 0x81)
    }
    private fun hasTerminalFailure(response: String) = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').any { it.trim() in failures }
    fun isNbcSessionReady(response: String): Boolean {
        val parsed = nbcFrames(response)
        return !parsed.incomplete && response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').none { it.trim() in failures } && parsed.messages.singleOrNull()?.bytes?.take(2) == listOf(0x50, 0x81)
    }
    fun isKnownDcu102(reference: String?) = reference == "9666484680"
    private fun messages(response: String, access: VinAccess): ObdMessages = when (access) {
        VinAccess.NBC_X250 -> nbcFrames(response)
        VinAccess.DCU102_ENGINE -> physicalFrames(response)
        VinAccess.STANDARD, VinAccess.CAN_PHYSICAL, VinAccess.KWP_PHYSICAL -> StandardObdFrames.parse(response)
    }
    private fun physicalFrames(response: String): ObdMessages {
        val parsed = StandardObdFrames.parse(response)
        val physical = parsed.messages.filter { !it.can && it.ecu == "10" }
        val wrongHeader = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').any { line ->
            val raw = normalize(line)
            if (raw.length < 10 || raw.length % 2 != 0 || !raw.matches(Regex("[0-9A-F]+"))) false
            else {
                val bytes = raw.chunked(2).map { it.toInt(16) }
                bytes[0] and 0x80 == 0 || bytes[1] != 0xF1 || bytes[2] != 0x10
            }
        }
        return ObdMessages(physical, parsed.incomplete || wrongHeader || physical.size != parsed.messages.size)
    }

    private fun nbcFrames(response: String): ObdMessages {
        val result = mutableListOf<ObdMessage>()
        var payload: MutableList<Int>? = null
        var length = 0
        var next: Int? = null
        var bad = false
        for (raw in response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n')) {
            val line = raw.trim()
            if (line.isEmpty() || line == "2190" || line == "1081" || line in failures) continue
            val compact = normalize(line)
            if (!compact.matches(Regex("[0-9A-F]+"))) continue
            if (!compact.startsWith("7C0") || compact.length % 2 != 1) { bad = true; continue }
            val b = compact.drop(3).chunked(2).map { it.toInt(16) }
            if (b.size !in 3..8 || b[0] != 0xF1) { bad = true; continue }
            val pci = b[1]
            when (pci shr 4) {
                0 -> {
                    val size = pci and 15
                    if (payload != null || size == 0 || size > b.size - 2) bad = true
                    else result += ObdMessage("7C0", b.drop(2).take(size), true)
                }
                1 -> {
                    if (payload != null || result.isNotEmpty() || b.size != 8) { bad = true; continue }
                    length = ((pci and 15) shl 8) or b[2]
                    if (length != 19) { bad = true; continue }
                    payload = b.drop(3).toMutableList(); next = null
                }
                2 -> {
                    val p = payload
                    val seq = pci and 15
                    if (p == null || (b.size != 8 && b.size - 2 != length - p.size) || (next == null && seq !in 0..1) || (next != null && seq != next)) { bad = true; continue }
                    p.addAll(b.drop(2)); next = (seq + 1) and 15
                    if (p.size >= length) { result += ObdMessage("7C0", p.take(length), true); payload = null }
                }
                else -> bad = true
            }
        }
        return ObdMessages(result, bad || payload != null)
    }
}








