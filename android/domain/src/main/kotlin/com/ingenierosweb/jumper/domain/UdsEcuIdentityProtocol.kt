package com.ingenierosweb.jumper.domain

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** DID meanings: udsoncan/common/dids.py; these four queries require no session or security access. */
object UdsEcuIdentityProtocol {
    val commands = listOf("22F197", "22F187", "22F189", "22F191")
    private val definitions = mapOf(
        "22F197" to ("system_name" to "Nombre del sistema o tipo de motor"),
        "22F187" to ("spare_part_number" to "Referencia de recambio del fabricante"),
        "22F189" to ("software_version" to "Versión de software del fabricante"),
        "22F191" to ("hardware_number" to "Número de hardware del fabricante"),
    )
    private val failures = setOf("?", "ERROR", "NO DATA", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET")
    private fun normalize(value: String) = value.uppercase(Locale.ROOT).filterNot(Char::isWhitespace)
    fun isAllowed(command: String) = normalize(command) in commands
    private fun messages(command: String, response: String): ObdMessages? {
        val lines = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').map(String::trim).filter(String::isNotEmpty)
            .filterNot { normalize(it) == command || it == "SEARCHING..." }
        val physicalFrame = Regex("(?:(?:7E[8-F]|18DAF1[0-9A-F]{2})\\s+(?:[0-8]\\s+)?(?:[0-9A-F]{2}\\s*)+|(?:7E[8-F]|18DAF1[0-9A-F]{2})(?:[0-9A-F]{2})+)")
        if (lines.any { !it.matches(physicalFrame) }) return null
        return StandardObdFrames.parse(lines.joinToString("\r")).takeUnless { it.incomplete }
    }
    fun matches(command: String, response: String, expectedEcu: String): Boolean {
        val c = normalize(command)
        if (!isAllowed(c)) return false
        val lines = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').map(String::trim).filter(String::isNotEmpty)
        if (lines.any { it.startsWith("AT") || it.startsWith("22") && normalize(it) != c }) return false
        if (lines.any { it in failures }) return true
        val prefix = listOf(0x62, c.substring(2, 4).toInt(16), c.takeLast(2).toInt(16))
        return messages(c, response)?.messages.orEmpty().any {
            it.can && it.ecu == expectedEcu.uppercase(Locale.ROOT) &&
                (it.bytes.take(3) == prefix || it.bytes.size == 3 && it.bytes.take(2) == listOf(0x7F, 0x22) && it.bytes[2] != 0x78)
        }
    }
    fun fields(command: String, response: String, expectedEcu: String): List<EcuIdentificationField> {
        val c = normalize(command)
        val definition = definitions[c] ?: return emptyList()
        val parsed = messages(c, response) ?: return emptyList()
        val group = parsed.messages.filter { it.can && it.ecu == expectedEcu.uppercase(Locale.ROOT) }.distinctBy { it.bytes }
        val final = group.filterNot { it.bytes == listOf(0x7F, 0x22, 0x78) }.singleOrNull() ?: return emptyList()
        val prefix = listOf(0x62, c.substring(2, 4).toInt(16), c.takeLast(2).toInt(16))
        if (final.bytes.take(3) != prefix || final.bytes.size <= 3) return emptyList()
        val data = final.bytes.drop(3).dropLastWhile { it == 0 || it == 0xFF }
        if (data.isEmpty() || data.size > 128 || data.any { it < 0x20 || it == 0x7F }) return emptyList()
        val value = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data.map(Int::toByte).toByteArray())).toString().trim()
        } catch (_: java.nio.charset.CharacterCodingException) { return emptyList() }
        if (value.isBlank() || value.any { it.isISOControl() }) return emptyList()
        return listOf(EcuIdentificationField(final.ecu, definition.first, definition.second, value, c,
            "UDS · DID ${c.takeLast(4)} · respuesta de la ECU; nombres ISO contrastados con udsoncan/common/dids.py"))
    }
}
