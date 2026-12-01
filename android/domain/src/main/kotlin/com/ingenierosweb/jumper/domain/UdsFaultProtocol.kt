package com.ingenierosweb.jumper.domain

import java.util.Locale

/** Read-only 19 02 and WWH 19 42 layouts checked against udsoncan/services/ReadDTCInformation.py.
 * DTC bytes remain original; 19 42 retains its explicit format and severity metadata. */
object UdsFaultProtocol {
    const val command = "1902FF"
    const val formatCommand = "1901FF"
    const val wwhCommand = "1942FFFFFF"
    private val failures = setOf("?", "ERROR", "NO DATA", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT: ERROR", "BUS INIT: ...ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET")
    private fun normalize(value: String) = value.uppercase(Locale.ROOT).filterNot(Char::isWhitespace)
    private fun lines(response: String) = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').map(String::trim).filter(String::isNotEmpty)
    private fun relevant(message: ObdMessage, subfunction: Int) = message.bytes.take(2) == listOf(0x59, subfunction) ||
        message.bytes.size == 3 && message.bytes.take(2) == listOf(0x7F, 0x19)
    private fun addressed(message: ObdMessage) = message.ecu == "ELM" || message.can &&
        message.ecu.matches(Regex("7E[8-F]|18DAF1[0-9A-F]{2}"))
    fun isAllowed(command: String) = normalize(command) in setOf(this.command, wwhCommand, formatCommand)

    data class DtcMetadata(val ecu: String, val statusAvailability: Int, val dtcFormat: Int, val count: Int)

    fun metadata(response: String, expectedEcu: String? = null): List<DtcMetadata> {
        val parsed = StandardObdFrames.parse(lines(response).filterNot { normalize(it) == formatCommand || it == "SEARCHING..." }.joinToString("\r"))
        if (parsed.incomplete || lines(response).any { line ->
            line in failures || line.startsWith("AT") || normalize(line).let {
                it != formatCommand && line != "SEARCHING..." && !line.matches(Regex("[0-9A-F :]+")) || it.startsWith("19") && it != formatCommand
            }
        }) return emptyList()
        return parsed.messages.filter { addressed(it) && it.ecu != "ELM" && relevant(it, 1) &&
            (expectedEcu == null || it.ecu == expectedEcu.uppercase(Locale.ROOT)) }.groupBy { it.ecu }.mapNotNull { (ecu, group) ->
            val final = group.distinctBy { it.bytes }.filterNot { it.bytes == listOf(0x7F, 0x19, 0x78) }.singleOrNull()?.bytes
            final?.takeIf { it.size == 6 && it.take(2) == listOf(0x59, 0x01) }
                ?.let { DtcMetadata(ecu, it[2], it[3], (it[4] shl 8) or it[5]) }
        }
    }

    fun requestHeader(ecu: String, protocol: ObdProtocol): String? {
        val source = ecu.uppercase(Locale.ROOT)
        return when (protocol) {
            ObdProtocol.CAN29_500, ObdProtocol.CAN29_250 -> if (source.matches(Regex("18DAF1[0-9A-F]{2}"))) "ATSH18DA${source.takeLast(2)}F1" else null
            ObdProtocol.CAN11_500, ObdProtocol.CAN11_250 -> if (source.matches(Regex("7E[8-F]"))) "ATSH${(source.toInt(16) - 8).toString(16).uppercase(Locale.ROOT)}" else null
            else -> null
        }
    }

    fun responseEcu(targetHeader: String): String? {
        val header = normalize(targetHeader)
        return when {
            header.matches(Regex("ATSH18DA[0-9A-F]{2}F1")) -> "18DAF1${header.substring(8, 10)}"
            header.matches(Regex("ATSH7E[0-7]")) -> (header.removePrefix("ATSH").toInt(16) + 8).toString(16).uppercase(Locale.ROOT)
            else -> null
        }
    }

    fun matches(command: String, response: String, expectedEcu: String? = null): Boolean {
        if (!isAllowed(command)) return false
        val request = normalize(command)
        val subfunction = request.substring(2, 4).toInt(16)
        val lines = lines(response)
        if (lines.any { it.startsWith("AT") || it.matches(Regex("19[0-9A-F ]+")) && normalize(it) != request }) return false
        if (lines.any { it in failures }) return true
        val parsed = StandardObdFrames.parse(response)
        return !parsed.incomplete && parsed.messages.any {
            addressed(it) && relevant(it, subfunction) && it.bytes != listOf(0x7F, 0x19, 0x78) &&
                (expectedEcu == null || it.ecu == expectedEcu.uppercase(Locale.ROOT))
        }
    }

    fun categories(response: String, expectedEcu: String? = null, command: String = this.command,
        metadata: List<DtcMetadata> = emptyList()): List<FaultCategory> {
        require(normalize(command) in setOf(this.command, wwhCommand)) { "Unsupported read-only DTC listing command" }
        val request = normalize(command)
        val wwh = request == wwhCommand
        val subfunction = if (wwh) 0x42 else 0x02
        val prefixLength = if (wwh) 6 else 3
        val recordLength = if (wwh) 5 else 4
        val parsed = StandardObdFrames.parse(response)
        val lines = lines(response)
        val terminal = lines.firstOrNull { it in failures }
        val messages = parsed.messages.filter { addressed(it) && relevant(it, subfunction) && (expectedEcu == null || it.ecu == expectedEcu.uppercase(Locale.ROOT)) }
        val result = messages.groupBy { it.ecu }.map { (ecu, group) ->
            val positive = group.filter { it.bytes.take(2) == listOf(0x59, subfunction) }.distinctBy { it.bytes }
            val allNegatives = group.filter { it.bytes.first() == 0x7F }.map { it.bytes[2] }.distinct()
            // ResponsePending is intermediate evidence, superseded by a final response from the same ECU.
            val negatives = if (positive.isNotEmpty() || allNegatives.any { it != 0x78 }) allNegatives.filter { it != 0x78 } else allNegatives
            val valid = positive.singleOrNull()?.bytes?.takeIf {
                it.size >= prefixLength && (it.size - prefixLength) % recordLength == 0
            }
            val availability = valid?.get(if (wwh) 3 else 2)
            val metadataDescription = if (wwh && valid != null) " · WWH grupo 0x%02X · severidad disponible 0x%02X · formato 0x%02X".format(Locale.ROOT, valid[2], valid[4], valid[5]) else ""
            val codes = valid?.drop(prefixLength)?.chunked(recordLength)?.map { record ->
                val raw = record.drop(if (wwh) 1 else 0).take(3).joinToString("") { "%02X".format(Locale.ROOT, it) }
                val status = record.last()
                val severity = if (wwh) " · severidad 0x%02X".format(Locale.ROOT, record[0]) else ""
                FaultCode(raw, ecu, "DTC UDS 0x$raw · estado 0x%02X".format(Locale.ROOT, status) + severity + metadataDescription,
                    rawDtc = raw, statusByte = status, statusAvailability = availability, sourceCommand = request,
                    dtcFormat = if (parsed.incomplete || terminal != null || negatives.isNotEmpty()) null
                        else if (wwh) valid[5] else metadata.singleOrNull { it.ecu == ecu && it.statusAvailability == availability }?.dtcFormat)
            }.orEmpty()
            val status = when {
                parsed.incomplete || terminal != null || positive.size > 1 || positive.isNotEmpty() && valid == null || positive.isNotEmpty() && negatives.isNotEmpty() -> FaultStatus.ERROR
                valid != null -> FaultStatus.OK
                negatives.size == 1 && negatives.single() in setOf(0x11, 0x12, 0x31) -> FaultStatus.UNSUPPORTED
                else -> FaultStatus.ERROR
            }
            val message = when {
                negatives.isNotEmpty() -> "ECU $ecu: respuesta negativa UDS ${negatives.joinToString { "7F 19 %02X".format(Locale.ROOT, it) }}"
                status == FaultStatus.ERROR -> "ECU $ecu: respuesta UDS incompleta, contradictoria o inválida"
                codes.isEmpty() -> "ECU $ecu: ningún DTC coincide con la máscara FF; no acredita otras ECU ni estados no disponibles"
                else -> "ECU $ecu: DTC y estado originales; formato de código sin identificar"
            }
            FaultCategory(FaultKind.UDS, status, codes, message + metadataDescription, ecu, request, availability, negatives.singleOrNull())
        }
        if (result.isNotEmpty()) return result
        return listOf(FaultCategory(FaultKind.UDS, when (terminal) {
            "NO DATA" -> FaultStatus.NO_DATA
            "?" -> FaultStatus.UNSUPPORTED
            else -> FaultStatus.ERROR
        }, emptyList(), "No hay una respuesta UDS válida a $request${terminal?.let { ": $it" }.orEmpty()}", ecu = expectedEcu, sourceCommand = request))
    }
}
