package com.ingenierosweb.jumper.domain

import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale

data class EcuIdentificationField(val ecu: String, val key: String, val label: String, val value: String, val command: String, val source: String)
data class EcuIdentificationReport(val utc: String, val fields: List<EcuIdentificationField>, val attemptedCommands: List<String>) {
    val partial: Boolean get() = attemptedCommands.filterNot { it.startsWith("AT") }.any { command -> fields.none { it.command == command } }
}

/** Identification only: no reset, session selection, security access or actuator services. */
object EcuIdentificationProtocol {
    val standardCommands = listOf("0904", "0906", "090A")
    val dcuCommands = listOf("2191", "2192", "2194", "2196", "2197", "2199")
    private data class Definition(val key: String, val label: String, val size: Int)
    private val dcuDefinitions = mapOf(
        "2191" to Definition("drawing_number", "Número de dibujo", 11),
        "2192" to Definition("hardware_number", "Número de hardware", 11),
        "2194" to Definition("software_number", "Número de software", 11),
        "2196" to Definition("homologation_number", "Número de homologación", 6),
        "2197" to Definition("iso_code", "Código ISO", 5),
        "2199" to Definition("programming_date", "Fecha de programación", 4),
    )
    private val knownIsoCodes = setOf("7507018557", "7507028558", "750704085D", "75078308DC", "750785085E")
    private val failures = setOf("?", "ERROR", "NO DATA", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT: ERROR", "BUS INIT: ...ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET")
    private const val dcuSource = "MES 5.5 · JTDM10 · identificadores 1A9x; equivalencia 219x contrastada en captura 2026-11-06"
    private fun normalize(value: String) = value.uppercase(Locale.ROOT).replace(Regex("\\s+"), "")
    private fun lines(response: String) = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    fun isAllowed(command: String, profile: VehicleProfile): Boolean {
        val c = normalize(command)
        return c in standardCommands || profile == VehicleProfile.JUMPER_DCU102 &&
            (c in dcuCommands || c in setOf("ATSH8110F1", ObdProtocol.KWP_FAST.header))
    }

    fun matches(command: String, response: String, profile: VehicleProfile): Boolean {
        val c = normalize(command)
        if (!isAllowed(c, profile)) return false
        val lines = lines(response)
        if (lines.any { it.startsWith("AT") && normalize(it) != c }) return false
        if (lines.any { it in failures }) return true
        if (c.startsWith("AT")) return lines.filter { normalize(it) != c } == listOf("OK")
        val parsed = messages(c, response) ?: return false
        if (parsed.incomplete) return false
        if (parsed.messages.size == 1) {
            val b = parsed.messages.single().bytes
            if (b.size == 3 && b.take(2) == listOf(0x7F, c.take(2).toInt(16))) return true
        }
        val prefix = if (c in standardCommands) listOf(0x49, c.takeLast(2).toInt(16)) else listOf(0x61, c.takeLast(2).toInt(16))
        // A complete empty or unsupported identifier still finishes this exchange; decoding decides whether it is useful.
        return parsed.messages.isNotEmpty() && parsed.messages.all { message ->
            message.bytes.take(2) == prefix || message.bytes.size == 3 && message.bytes.take(2) == listOf(0x7F, c.take(2).toInt(16))
        }
    }

    fun fields(command: String, response: String, profile: VehicleProfile): List<EcuIdentificationField> {
        val c = normalize(command)
        if (!isAllowed(c, profile) || c.startsWith("AT") || lines(response).any { it in failures }) return emptyList()
        val parsed = messages(c, response) ?: return emptyList()
        if (parsed.incomplete || parsed.messages.isEmpty() || parsed.messages.any { it.ecu == "ELM" }) return emptyList()
        if (c in dcuCommands) {
            val message = parsed.messages.singleOrNull() ?: return emptyList()
            val definition = dcuDefinitions.getValue(c)
            val bytes = message.bytes
            if (bytes.size != definition.size + 2 || bytes.take(2) != listOf(0x61, c.takeLast(2).toInt(16))) return emptyList()
            val data = bytes.drop(2)
            val value = when (definition.key) {
                "iso_code" -> data.joinToString("") { "%02X".format(it) }
                "programming_date" -> date(data)
                else -> text(data)
            } ?: return emptyList()
            val field = EcuIdentificationField(message.ecu, definition.key, definition.label, value, c, dcuSource)
            if (definition.key != "iso_code" || value !in knownIsoCodes) return listOf(field)
            val source = "MES 5.5 · JTDM10 · correspondencia del código ISO leído en identificaciones_iso; identificación por catálogo"
            return listOf(field,
                EcuIdentificationField(message.ecu, "manufacturer", "Fabricante ECU (catálogo)", "Visteon", c, source),
                EcuIdentificationField(message.ecu, "ecu_model", "Modelo ECU (catálogo)", "CF4/EOBD Diesel Injection (2.2)", c, source))
        }
        val pid = c.takeLast(2).toInt(16)
        val negatives = parsed.messages.filter { it.bytes.size == 3 && it.bytes.take(2) == listOf(0x7F, 0x09) }
        val positive = parsed.messages - negatives.toSet()
        if (positive.any { it.bytes.take(2) != listOf(0x49, pid) } || positive.any { message -> negatives.any { it.ecu == message.ecu } }) return emptyList()
        val definition = when (c) {
            "0904" -> Definition("calibration_id", "Identificador de calibración (CALID)", 16)
            "0906" -> Definition("calibration_verification", "Verificación de calibración (CVN)", 4)
            else -> Definition("ecu_name", "Nombre ECU", 20)
        }
        val fields = mutableListOf<EcuIdentificationField>()
        for ((ecu, group) in positive.groupBy { it.ecu }) {
            val records: List<List<Int>> = if (group.size == 1 && group[0].bytes.size >= 3 + definition.size) {
                val bytes = group[0].bytes
                val count = bytes[2]
                val expectedSize = 3 + count * definition.size
                // Fiesta capture: complete CALID payload has one extra NUL after its fixed-width records.
                val trailingCalidNul = c == "0904" && group[0].can && bytes.size == expectedSize + 1 && bytes.last() == 0
                if (count !in 1..16 || bytes.size != expectedSize && !trailingCalidNul || c == "090A" && count != 1) return emptyList()
                bytes.take(expectedSize).drop(3).chunked(definition.size)
            } else {
                // ISO 9141/14230 uses ordered four-byte records instead of a CAN item count.
                if (group.any { it.can || it.bytes.size != 7 } || group.map { it.bytes[2] } != (1..group.size).toList()) return emptyList()
                val data = group.flatMap { it.bytes.drop(3) }
                if (data.isEmpty() || data.size % definition.size != 0 || c == "090A" && data.size != 20) return emptyList()
                data.chunked(definition.size)
            }
            for ((index, record) in records.withIndex()) {
                val value = if (c == "0906") record.joinToString("") { "%02X".format(it) } else text(record)
                if (value == null) return emptyList()
                fields += EcuIdentificationField(ecu, definition.key, definition.label + if (records.size > 1) " ${index + 1}" else "", value, c, "OBD estándar · servicio 09 · PID ${c.takeLast(2)}")
            }
        }
        return fields.toList()
    }

    private fun messages(command: String, response: String): ObdMessages? {
        val data = lines(response).filterNot { normalize(it) == command || it in setOf("SEARCHING...", "BUS INIT: OK") }
        if (data.any { it == "OK" || it.startsWith("AT") || !it.matches(Regex("[0-9A-F :]+")) }) return null
        if (command in dcuCommands) {
            // Never infer source 10 from a selected profile or a headerless application payload.
            if (data.any { line ->
                val raw = normalize(line)
                if (raw.length < 10 || raw.length % 2 != 0 || !raw.matches(Regex("[0-9A-F]+"))) true
                else {
                    val bytes = raw.chunked(2).map { it.toInt(16) }
                    bytes[0] and 0x80 == 0 || bytes[1] != 0xF1 || bytes[2] != 0x10
                }
            }) return null
        }
        return StandardObdFrames.parse(data.joinToString("\r"))
    }

    private fun text(data: List<Int>): String? = data.takeIf { it.all { byte -> byte == 0 || byte in 0x20..0x7E } }
        ?.map { if (it == 0) ' ' else it.toChar() }?.joinToString("")?.trim()?.takeIf { it.isNotEmpty() }

    private fun date(data: List<Int>): String? {
        if (data.any { it and 15 > 9 || it shr 4 > 9 }) return null
        val digits = data.joinToString("") { "%02X".format(it) }
        return try { LocalDate.of(digits.take(4).toInt(), digits.substring(4, 6).toInt(), digits.takeLast(2).toInt()).toString() }
        catch (_: DateTimeException) { null }
    }
}
