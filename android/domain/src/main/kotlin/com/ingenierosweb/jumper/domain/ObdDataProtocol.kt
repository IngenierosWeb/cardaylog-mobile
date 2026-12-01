package com.ingenierosweb.jumper.domain

import java.util.Locale

enum class ObdDialect { CLASSIC, UDS }

/** OBD data identifiers use F4 + PID in ISO 27145/OBDonUDS. No manufacturer DID guessing. */
object ObdDataProtocol {
    private val classic = (StandardObdProtocol.liveCommands + StandardObdProtocol.supportCommands + "0101").toSet()
    private val udsCommands = classic.map { "22F4${it.takeLast(2)}" }.toSet() + setOf("22F490", "22F491", "22F190")
    private val failures = setOf("?", "ERROR", "NO DATA", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT: ERROR", "BUS INIT: ...ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET")
    private fun normalize(value: String) = value.uppercase(Locale.ROOT).filterNot(Char::isWhitespace)
    fun command(classicCommand: String, dialect: ObdDialect): String {
        val command = normalize(classicCommand)
        return if (dialect == ObdDialect.UDS && command in classic) "22F4${command.takeLast(2)}" else command
    }
    fun isAllowed(command: String): Boolean = normalize(command) in udsCommands

    fun matches(command: String, response: String): Boolean {
        val c = normalize(command)
        if (!isAllowed(c)) return false
        val lines = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').map(String::trim).filter(String::isNotEmpty)
        if (lines.any { it.startsWith("AT") || it.startsWith("22") && normalize(it) != c && it.matches(Regex("[0-9A-F ]+")) && it.length <= 6 }) return false
        if (lines.any { it in failures }) return true
        val parsed = StandardObdFrames.parse(response)
        if (parsed.incomplete) return false
        val prefix = listOf(0x62, c.substring(2, 4).toInt(16), c.substring(4, 6).toInt(16))
        return parsed.messages.any { it.bytes.take(3) == prefix || it.bytes.size == 3 && it.bytes.take(2) == listOf(0x7F, 0x22) }
    }

    /** Returns complete classic payloads for the existing validated PID decoders, retaining ECU identity. */
    fun standardResponse(classicCommand: String, response: String, dialect: ObdDialect): String {
        if (dialect == ObdDialect.CLASSIC) return response
        val c = normalize(classicCommand)
        if (c !in classic || response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').any { it.trim() in failures }) return "NO DATA"
        val parsed = StandardObdFrames.parse(response)
        if (parsed.incomplete) return "NO DATA"
        val pid = c.takeLast(2).toInt(16)
        val expected = when {
            c in StandardObdProtocol.supportCommands || c == "0101" -> 4
            c in setOf("0103", "010C", "0110", "0114", "0115", "0142", "015E") -> 2
            else -> 1
        }
        val messages = parsed.messages.filter { it.bytes.take(3) == listOf(0x62, 0xF4, pid) && it.bytes.size == expected + 3 }
        if (messages.groupBy { it.ecu }.values.any { group -> group.map { it.bytes }.distinct().size > 1 }) return "NO DATA"
        return messages.joinToString("\r") { message ->
            val bytes = listOf(0x41, pid) + message.bytes.drop(3)
            val payload = bytes.joinToString(" ") { "%02X".format(Locale.ROOT, it) }
            if (message.ecu != "ELM" && message.can) "${message.ecu} %02X $payload".format(Locale.ROOT, bytes.size) else payload
        }.ifEmpty { "NO DATA" }
    }

    fun responseCompatible(protocol: ObdProtocol, response: String): Boolean {
        val parsed = StandardObdFrames.parse(response)
        return !parsed.incomplete && parsed.messages.isNotEmpty() && parsed.messages.all { message ->
            when (protocol) {
                ObdProtocol.CAN11_500, ObdProtocol.CAN11_250 -> message.can && message.ecu.matches(Regex("7E[8-F]"))
                ObdProtocol.CAN29_500, ObdProtocol.CAN29_250 -> message.can && message.ecu.matches(Regex("18DAF1[0-9A-F]{2}"))
                else -> !message.can
            }
        }
    }
}
