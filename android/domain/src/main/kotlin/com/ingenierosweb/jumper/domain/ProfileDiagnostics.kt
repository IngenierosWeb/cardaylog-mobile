package com.ingenierosweb.jumper.domain

import java.util.Locale

/** The only types a private profile can pass to the physical exchange. */
sealed interface ProfileReadCommand {
    val command: String
    fun matches(response: String, ecu: String): Boolean
}

private fun adapterReply(command: String, response: String): Boolean =
    response.replace('>', '\n').lineSequence().map(String::trim).filter { it.isNotEmpty() && it != command }
        .toList().let { it == listOf("OK") || it == listOf("?") || it == listOf("ERROR") }

class ProfileRoute private constructor(override val command: String, private val canSource: String?,
    private val serialSetup: List<String> = emptyList()) : ProfileReadCommand {
    val switchesBus get() = serialSetup.isNotEmpty()
    fun preparation(): List<ProfileReadCommand> = serialSetup.map(::ReceiveFilter)
    private class ReceiveFilter(override val command: String) : ProfileReadCommand {
        override fun matches(response: String, ecu: String) = adapterReply(command, response)
    }
    fun receiveFilter(): ProfileReadCommand? = canSource?.let { ReceiveFilter("ATCRA$it") }
    fun resetFilter(): ProfileReadCommand? = canSource?.let { ReceiveFilter("ATCRA") }

    override fun matches(response: String, ecu: String): Boolean = adapterReply(command, response)

    companion object {
        fun forSerialFaultMemory(ecu: String, requestEcu: String, setup: List<String>): ProfileRoute? {
            if (ecu != requestEcu || !ecu.matches(Regex("[0-9A-F]{2}")) || ecu in setOf("00","F1","FF")) return null
            if (setup.size != 8 || setup.take(3) != listOf("ATH1", "ATCRA", ObdProtocol.ISO9141.command) ||
                !setup[3].matches(Regex("ATIB(10|48|96)")) || setup[4] != "ATBI" ||
                !setup[5].matches(Regex("ATAT[012]")) || !setup[6].matches(Regex("ATST[0-9A-F]{2}")) ||
                !setup.last().startsWith("ATSH") || setup.last().removePrefix("ATSH") != "44${ecu}F1") return null
            return ProfileRoute(setup.last(), null, setup.dropLast(1))
        }

        fun forObservedEcu(protocol: ObdProtocol, ecu: String, requestEcu: String, observed: Set<String>): ProfileRoute? {
            if (ecu !in observed) return null
            return physicalRoute(protocol, ecu, requestEcu)
        }

        fun forAssignedCanModule(protocol: ObdProtocol, ecu: String, requestEcu: String): ProfileRoute? {
            if (protocol !in setOf(ObdProtocol.CAN11_500, ObdProtocol.CAN11_250)) return null
            return physicalRoute(protocol, ecu, requestEcu)
        }

        private fun physicalRoute(protocol: ObdProtocol, ecu: String, requestEcu: String): ProfileRoute? {
            val header = when (protocol) {
                ObdProtocol.CAN11_500, ObdProtocol.CAN11_250 -> {
                    if (!ecu.matches(Regex("[0-9A-F]{3}")) || !requestEcu.matches(Regex("[0-9A-F]{3}"))) return null
                    val destination = requestEcu.toInt(16)
                    // Restrict OEM pairs to the diagnostic range and prohibit broadcast routing.
                    if (destination !in 0x700..0x7E7 || destination == 0x7DF || ecu == "7DF" || ecu.toInt(16) != destination + 8) return null
                    "ATSH$requestEcu"
                }
                ObdProtocol.CAN29_250, ObdProtocol.CAN29_500 -> {
                    if (ecu.takeLast(2) in setOf("F1", "FF")) return null
                    val derived = UdsFaultProtocol.requestHeader(ecu, protocol) ?: return null
                    if (derived != "ATSH$requestEcu") return null
                    derived
                }
                ObdProtocol.KWP_FAST, ObdProtocol.KWP_SLOW -> {
                    if (!ecu.matches(Regex("[0-9A-F]{2}")) || ecu in setOf("00", "F1", "FF") || ecu != requestEcu) return null
                    "ATSH81${ecu}F1"
                }
                else -> return null
            }
            return ProfileRoute(header, ecu.takeIf { protocol !in setOf(ObdProtocol.KWP_FAST, ObdProtocol.KWP_SLOW) })
        }
    }
}

enum class DiagnosticFormat(val wireName: String) {
    ASCII("ascii"), HEX("hex"), COUNT("uint8_count"), DTC("dtc_counted_status"), SERIAL_DTC("dtc_padded_pairs")
}

class ProfileDiagnosticRead(
    override val command: String, val label: String, val format: DiagnosticFormat,
    private val offset: Int = 0, private val width: Int? = null,
) : ProfileReadCommand {
    init {
        require(label.length in 1..96 && label.none(Char::isISOControl))
        require(when (format) {
            DiagnosticFormat.DTC -> command.matches(Regex("1800[0-9A-F]{4}"))
            DiagnosticFormat.SERIAL_DTC -> command.length == 2 && command.toIntOrNull(16) == 0x13
            else -> command.matches(Regex("21[0-9A-F]{2}|22[0-9A-F]{4}"))
        })
        require(offset in 0..64 && (width == null || width in 1..128))
        require(format != DiagnosticFormat.DTC || offset == 0 && width == null)
        require(format != DiagnosticFormat.COUNT || width == null || width == 1)
    }
    private val request = command.chunked(2).map { it.toInt(16) }
    private val prefix = listOf(request.first() + 0x40) + if (format == DiagnosticFormat.DTC) emptyList() else request.drop(1)
    private val terminal = setOf("NO DATA", "?", "ERROR", "CAN ERROR", "UNABLE TO CONNECT", "BUS ERROR", "STOPPED")

    private fun lines(response: String) = response.replace('>', '\n').lineSequence().map(String::trim)
        .filter { it.isNotEmpty() && it != command }.toList()
    private fun finalPayload(lines: List<String>, ecu: String): List<Int>? {
        if (lines.isEmpty() || lines.any { !it.matches(Regex("[0-9A-Fa-f :]+")) }) return null
        val frames = StandardObdFrames.parse(lines.joinToString("\r"))
        if (frames.incomplete || frames.messages.any { it.ecu != ecu || it.ecu == "ELM" }) return null
        return frames.messages.map { it.bytes }.filterNot { it == listOf(0x7F, request.first(), 0x78) }.singleOrNull()
    }

    override fun matches(response: String, ecu: String): Boolean {
        val lines = lines(response)
        if (lines.singleOrNull() in terminal) return true
        if (format == DiagnosticFormat.SERIAL_DTC) return serialFaultPayloads(lines, ecu) != null
        val bytes = finalPayload(lines, ecu) ?: return false
        return bytes.take(prefix.size) == prefix || bytes.size == 3 && bytes.take(2) == listOf(0x7F, request.first())
    }

    fun decode(response: String, ecu: String): ModuleHistoryRead {
        fun result(status: FaultStatus, detail: String, responded: Boolean = false) =
            ModuleHistoryRead(command, status, message = "$label · $detail", ecuResponded = responded)
        val lines = lines(response)
        if (lines.singleOrNull() in terminal) return result(if (lines.single() == "NO DATA") FaultStatus.NO_DATA else FaultStatus.ERROR,
            "no se recibió una lectura")
        if (format == DiagnosticFormat.SERIAL_DTC) {
            val frames = serialFaultPayloads(lines, ecu) ?: return result(FaultStatus.ERROR, "trama de averías incompleta")
            if (frames.first().first() == 0x7F) {
                val code = frames.single().last()
                return result(if (code in setOf(0x11, 0x12, 0x31)) FaultStatus.UNSUPPORTED else FaultStatus.ERROR,
                    "consulta rechazada", true).copy(negativeResponseCode = code)
            }
            val pairs = frames.flatMap { it.drop(1).chunked(2) }
            val records = pairs.takeWhile { it != listOf(0,0) }
            if (pairs.drop(records.size).any { it != listOf(0,0) } || records.distinct().size != records.size)
                return result(FaultStatus.ERROR, "lista de averías ambigua", true)
            val codes = records.map { (a,b) ->
                val code = "%c%d%X%02X".format(Locale.ROOT, "PCBU"[a shr 6], (a shr 4) and 3, a and 15, b)
                FaultCode(code, ecu, "Avería almacenada", rawDtc = "%02X%02X".format(Locale.ROOT,a,b), sourceCommand = command)
            }
            return result(FaultStatus.OK, "lista recibida", true).copy(faultCount = codes.size, codes = codes)
        }
        val bytes = finalPayload(lines, ecu) ?: return result(FaultStatus.ERROR, "respuesta incompleta o de otro origen")
        if (bytes.size == 3 && bytes.take(2) == listOf(0x7F, request.first())) {
            val nrc = bytes.last()
            return result(if (nrc in setOf(0x11, 0x12, 0x31)) FaultStatus.UNSUPPORTED else FaultStatus.ERROR,
                "consulta rechazada", true).copy(negativeResponseCode = nrc)
        }
        if (bytes.take(prefix.size) != prefix) return result(FaultStatus.ERROR, "identificador de respuesta distinto")
        val data = bytes.drop(prefix.size)
        if (format == DiagnosticFormat.DTC) {
            val count = data.firstOrNull() ?: return result(FaultStatus.ERROR, "falta el contador", true)
            if (data.size != 1 + 3 * count) return result(FaultStatus.ERROR, "longitud de lista incorrecta", true)
            val records = data.drop(1).chunked(3)
            if (records.any { it[0] == 0 && it[1] == 0 } || records.distinctBy { it.take(2) }.size != records.size)
                return result(FaultStatus.ERROR, "lista de códigos ambigua", true)
            val codes = records.map { (a, b, status) ->
                val code = "%c%d%X%02X".format(Locale.ROOT, "PCBU"[a shr 6], (a shr 4) and 3, a and 15, b)
                FaultCode(code, ecu, "Estado comunicado 0x%02X".format(Locale.ROOT, status),
                    rawDtc = "%02X%02X".format(Locale.ROOT, a, b), statusByte = status, sourceCommand = command)
            }
            return result(FaultStatus.OK, "lista recibida", true).copy(faultCount = count, codes = codes)
        }
        val selected = data.drop(offset)
        if (selected.isEmpty() || selected.size > 128 || width != null && selected.size != width)
            return result(FaultStatus.ERROR, "longitud de dato incorrecta", true)
        if (format == DiagnosticFormat.COUNT) return selected.singleOrNull()?.let {
            result(FaultStatus.OK, "contador recibido", true).copy(faultCount = it)
        } ?: result(FaultStatus.ERROR, "contador inválido", true)
        val value = if (format == DiagnosticFormat.HEX) selected.joinToString("") { "%02X".format(Locale.ROOT, it) } else {
            val text = selected.dropLastWhile { it == 0 }
            if (text.isEmpty() || text.any { it !in 0x20..0x7E })
                return result(FaultStatus.ERROR, "texto inválido", true)
            text.map(Int::toChar).joinToString("").trim().ifEmpty { return result(FaultStatus.ERROR, "campo vacío", true) }
        }
        return result(FaultStatus.OK, "identificación recibida", true).copy(identityFields = mapOf(label to value))
    }

    private fun serialFaultPayloads(lines: List<String>, ecu: String): List<List<Int>>? {
        if (lines.size !in 1..128) return null
        return lines.map { line ->
            val compact = line.filterNot(Char::isWhitespace)
            if (!compact.matches(Regex("(?:[0-9A-Fa-f]{2}){5,11}"))) return null
            val bytes = compact.chunked(2).map { it.toInt(16) }
            if (bytes[0] and 15 != 4 || (bytes[0] shr 4) + 1 != bytes.size || bytes[1] != 0xF1 ||
                bytes[2] != ecu.toIntOrNull(16) || bytes.dropLast(1).sum() and 255 != bytes.last()) return null
            val data = bytes.subList(3, bytes.lastIndex)
            if (!(data.size == 7 && data.first() == request.first() + 0x40) &&
                !(lines.size == 1 && data.size == 6 && data.take(2) == listOf(0x7F, request.first()))) return null
            data
        }
    }
}
