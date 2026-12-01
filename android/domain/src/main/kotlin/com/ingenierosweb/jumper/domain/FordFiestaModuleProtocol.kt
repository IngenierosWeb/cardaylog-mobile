package com.ingenierosweb.jumper.domain

import java.util.Locale

data class FordModuleTarget(val id: String, val label: String, val protocol: ObdProtocol,
    val requestHeader: String, val responseEcu: String)

data class FordModuleRead(val command: String, val status: FaultStatus,
    val identityFields: Map<String, String> = emptyMap(), val faultCount: Int? = null,
    val codes: List<FaultCode> = emptyList(), val message: String = "",
    val negativeResponseCode: Int? = null, val rawResponse: String = "", val ecuResponded: Boolean = false)

data class FordModuleResult(val target: FordModuleTarget, val reads: List<FordModuleRead>) {
    private val diagnosticReads: List<FordModuleRead> get() = reads.filterNot { it.command.startsWith("AT") }
    private val counts: List<Int> get() = diagnosticReads.filter { it.status == FaultStatus.OK && it.command in setOf("220200", "13") + FordIpcFaultProtocol.commands }.mapNotNull { it.faultCount }
    val ecuResponded: Boolean get() = reads.any { it.ecuResponded }
    val identityFields: Map<String, String> get() = reads.filter { it.status == FaultStatus.OK }.flatMap { it.identityFields.entries }.associate { it.toPair() }
    val faultCount: Int? get() = if (counts.distinct().size > 1) null else
        diagnosticReads.singleOrNull { it.command == "220200" && it.status == FaultStatus.OK }?.faultCount ?:
            diagnosticReads.lastOrNull { it.command in FordIpcFaultProtocol.commands && it.status == FaultStatus.OK }?.faultCount
    val codes: List<FaultCode> get() = reads.filter { it.status == FaultStatus.OK }.flatMap { it.codes }.distinctBy { it.rawDtc }
    val status: FaultStatus get() = when {
        counts.distinct().size > 1 -> FaultStatus.ERROR
        reads.any { it.status == FaultStatus.ERROR } -> FaultStatus.ERROR
        reads.any { it.command.startsWith("AT") && it.status == FaultStatus.UNSUPPORTED } -> FaultStatus.UNSUPPORTED
        diagnosticReads.isEmpty() -> FaultStatus.NO_DATA
        diagnosticReads.any { it.status == FaultStatus.OK } -> FaultStatus.OK
        diagnosticReads.all { it.status == FaultStatus.UNSUPPORTED } -> FaultStatus.UNSUPPORTED
        else -> FaultStatus.NO_DATA
    }
}

data class FordModuleReport(val utc: String, val modules: List<FordModuleResult>)

/** Closed reads observed on Fiesta 2002.25. Ford GDS v2003.0 sections 18.3, 6.3.2.3 and A.7:
 * https://www.cds.caltech.edu/~murray/dgc05/upload/c/c0/Part1_v2003.0.pdf
 * Ford-9141 is NOT ISO14230: upper header nibble counts remaining bytes including checksum.
 * Mode53 carries exactly three big-endian 16-bit DTCs per message, padded with zero pairs.
 * Identification follows GDS16.7.4–16.7.7; raw transport remains available in every read. */
object FordFiestaModuleProtocol {
    val targets = listOf(
        FordModuleTarget("PCM", "Motor (PCM)", ObdProtocol.CAN11_500, "ATSH7E0", "7E8"),
        FordModuleTarget("IPC", "Cuadro (IPC)", ObdProtocol.CAN11_500, "ATSH720", "728"),
        FordModuleTarget("ABS", "ABS", ObdProtocol.ISO9141, "ATSH6428F1", "28"),
        FordModuleTarget("RCM", "Airbag (RCM)", ObdProtocol.ISO9141, "ATSH6458F1", "58"),
        FordModuleTarget("GEM", "Carrocería (GEM)", ObdProtocol.ISO9141, "ATSH6452F1", "52"))
    private val identityKeys = linkedMapOf("22E200" to "Software (E200)", "22E21A" to "Prefijo de referencia Ford",
        "22E217" to "Base de referencia Ford", "22E219" to "Sufijo de referencia Ford")
    private val terminals = setOf("NO DATA", "?", "ERROR", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET", "BUS INIT: ERROR", "BUS INIT: ...ERROR")
    private fun normalize(value: String) = value.uppercase(Locale.ROOT).filterNot(Char::isWhitespace)
    fun target(id: String): FordModuleTarget? = targets.singleOrNull { it.id == id.uppercase(Locale.ROOT) }
    private fun known(target: FordModuleTarget) = target in targets
    fun configuration(target: FordModuleTarget): List<String> {
        require(known(target))
        return if (target.protocol == ObdProtocol.CAN11_500) listOf("ATH1", "ATSP6", "ATCAF1", "ATCFC1", target.requestHeader, "ATCRA${target.responseEcu}")
        else listOf("ATH1", "ATCRA", "ATSP3", "ATIB10", "ATBI", "ATAT0", "ATST64", target.requestHeader)
    }
    fun queries(target: FordModuleTarget): List<String> {
        require(known(target))
        return identityKeys.keys.toList() + "220200" + when {
            target.protocol == ObdProtocol.ISO9141 -> listOf("13")
            target.id == "IPC" -> listOf(FordIpcFaultProtocol.storedCommand)
            else -> emptyList()
        }
    }
    fun commandConfiguration(target: FordModuleTarget, command: String): List<String> {
        require(known(target) && (normalize(command) in queries(target) || target.id == "IPC" && normalize(command) == FordIpcFaultProtocol.supportedCommand))
        return listOf(if (target.protocol == ObdProtocol.ISO9141 && normalize(command) == "13")
            "ATSH44${target.responseEcu}F1" else target.requestHeader)
    }
    fun isAllowed(target: FordModuleTarget, command: String): Boolean = known(target) &&
        (normalize(command) in queries(target) || target.id == "IPC" && normalize(command) == FordIpcFaultProtocol.supportedCommand || normalize(command) in configuration(target) ||
            target.protocol == ObdProtocol.ISO9141 && normalize(command) == "ATSH44${target.responseEcu}F1")

    /** Family evidence from Ford Fiesta 2002.25 Identification Codes; never uses editable model text. */
    fun supportsVin(vin: String?): Boolean {
        val value = vin?.let(VinIdentity::normalize) ?: return false
        return value.matches(Regex("WF0[CDH]XX(?:GA|WP)J[CDH][2-7][A-HJ-NPR-Y][0-9]{5}")) && value[3] == value[9]
    }

    fun matches(target: FordModuleTarget, command: String, response: String): Boolean {
        if (!isAllowed(target, command)) return false
        val request = normalize(command)
        val lines = lines(response).filterNot { normalize(it) == request }
        if (request.startsWith("AT")) return lines == listOf("OK") || lines.singleOrNull() in terminals
        val read = parse(target, request, response)
        if (target.id == "IPC" && request in FordIpcFaultProtocol.commands && read.negativeResponseCode == 0x78) return false
        return read.ecuResponded || lines.singleOrNull() in terminals
    }

    fun parse(target: FordModuleTarget, command: String, response: String): FordModuleRead {
        val request = normalize(command)
        fun result(status: FaultStatus, message: String, responded: Boolean = false, nrc: Int? = null) =
            FordModuleRead(request, status, message = message, negativeResponseCode = nrc, rawResponse = response, ecuResponded = responded)
        if (!isAllowed(target, request)) return result(FaultStatus.ERROR, "Consulta fuera del perfil de lectura")
        val lines = lines(response).filterNot { normalize(it) == request }
        if (request.startsWith("AT")) return result(when {
            lines == listOf("OK") -> FaultStatus.OK
            lines == listOf("?") -> FaultStatus.UNSUPPORTED
            lines == listOf("NO DATA") -> FaultStatus.NO_DATA
            else -> FaultStatus.ERROR
        }, lines.joinToString(" · "))
        val terminal = lines.singleOrNull()?.takeIf { it in terminals }
        if (terminal != null) return result(when (terminal) { "NO DATA" -> FaultStatus.NO_DATA; "?" -> FaultStatus.UNSUPPORTED; else -> FaultStatus.ERROR }, terminal)
        val payloads = physical(target, lines) ?: return result(FaultStatus.ERROR, "Trama incompleta, dirección o checksum inválidos")
        if (payloads.isEmpty()) return result(FaultStatus.NO_DATA, "Sin respuesta del módulo")
        if (target.id == "IPC" && request in FordIpcFaultProtocol.commands) return FordIpcFaultProtocol.decode(request, payloads, response)
        val service = request.take(2).toInt(16)
        val negatives = payloads.filter { it.firstOrNull() == 0x7F }
        if (negatives.isNotEmpty()) {
            if (payloads.size != 1) return result(FaultStatus.ERROR, "Respuestas contradictorias")
            val data = negatives.single()
            val nrc = when {
                target.protocol == ObdProtocol.CAN11_500 && data.size == 3 && data[1] == service -> data[2]
                target.protocol == ObdProtocol.ISO9141 && data.size == 6 && data[1] == service &&
                    (request == "13" || data.subList(2, 4) == hex(request.drop(2))) -> data.last()
                else -> return result(FaultStatus.ERROR, "Respuesta negativa ajena o incompleta")
            }
            return result(if (nrc in setOf(0x11, 0x12, 0x31)) FaultStatus.UNSUPPORTED else FaultStatus.ERROR,
                "Respuesta negativa del módulo: 0x%02X".format(Locale.ROOT, nrc), true, nrc)
        }
        if (request == "13") {
            if (payloads.any { it.size != 7 || it.first() != 0x53 }) return result(FaultStatus.ERROR, "Listado Ford incompleto")
            val pairs = payloads.flatMap { it.drop(1).chunked(2) }
            val firstPad = pairs.indexOfFirst { it == listOf(0, 0) }
            if (firstPad >= 0 && pairs.drop(firstPad).any { it != listOf(0, 0) }) return result(FaultStatus.ERROR, "Relleno Ford intercalado")
            val records = pairs.take(if (firstPad < 0) pairs.size else firstPad)
            if (records.distinct().size != records.size) return result(FaultStatus.ERROR, "DTC duplicados; listado ambiguo")
            val codes = records.map { pair ->
                val raw = display(pair).replace(" ", "")
                val code = "PCBU"[pair[0] shr 6].toString() + ((pair[0] shr 4) and 3) + "%01X%02X".format(Locale.ROOT, pair[0] and 15, pair[1])
                FaultCode(code, target.responseEcu, "DTC Ford almacenado $code · consultar documentación del módulo", rawDtc = raw, sourceCommand = request)
            }
            return FordModuleRead(request, FaultStatus.OK, faultCount = codes.size, codes = codes,
                message = "Memoria continua Ford leída; no incluye pruebas de actuadores", rawResponse = response, ecuResponded = true)
        }
        val bytes = payloads.singleOrNull() ?: return result(FaultStatus.ERROR, "Respuesta duplicada o contradictoria")
        val prefix = listOf(0x62) + hex(request.drop(2))!!
        val data = bytes.drop(3)
        val expectedSize = when (request) { "220200" -> 1; "22E200" -> 3; "22E219" -> 2; else -> 4 }
        if (bytes.take(3) != prefix || data.size != expectedSize) return result(FaultStatus.ERROR, "DID o longitud de datos incorrectos")
        if (request == "220200") return FordModuleRead(request, FaultStatus.OK, faultCount = data.single(),
            message = "Contador continuo del módulo; no identifica por sí solo los códigos", rawResponse = response, ecuResponded = true)
        return FordModuleRead(request, FaultStatus.OK, identityFields = identity(request, data),
            rawResponse = response, ecuResponded = true)
    }

    private fun identity(request: String, data: List<Int>): Map<String, String> {
        val decoded: String? = when (request) {
            "22E200" -> runCatching {
                val date = java.time.LocalDate.of(1900 + data[2], data[0] and 15, data[1])
                "Revisión ${data[0] shr 4} · publicación $date"
            }.getOrNull()
            "22E21A" -> data.takeIf { bytes -> bytes.all { it in 0x30..0x39 || it in 0x41..0x5A } }
                ?.map(Int::toChar)?.joinToString("")
            "22E217" -> if (data[1] <= 35 && data[2] <= 35) {
                val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
                ("%02X".format(Locale.ROOT, data[0]) + alphabet[data[1]] + alphabet[data[2]] + "%02X".format(Locale.ROOT, data[3])).trimStart('0')
            } else null
            "22E219" -> {
                val alphabet = "ABCDEFGHJKLMNPRSTUVXYZ"
                val basic = data[0] shr 1
                val alternate = ((data[0] and 1) shl 3) or (data[1] shr 5)
                val revision = data[1] and 31
                if (basic < alphabet.length && revision < alphabet.length && alternate <= 9)
                    alphabet[basic].toString() + (if (alternate == 0) "" else alternate.toString()) + alphabet[revision]
                else null
            }
            else -> null
        }
        return mapOf((identityKeys.getValue(request) + if (decoded == null) " · datos sin interpretar" else "") to (decoded ?: display(data)))
    }

    private fun lines(response: String) = response.uppercase(Locale.ROOT).replace('>', '\n').split('\r', '\n').map(String::trim).filter(String::isNotEmpty)
    private fun hex(value: String): List<Int>? {
        val compact = normalize(value)
        return if (compact.isNotEmpty() && compact.length % 2 == 0 && compact.matches(Regex("[0-9A-F]+"))) compact.chunked(2).map { it.toInt(16) } else null
    }
    private fun display(bytes: List<Int>) = bytes.joinToString(" ") { "%02X".format(Locale.ROOT, it) }

    private fun physical(target: FordModuleTarget, lines: List<String>): List<List<Int>>? {
        if (target.protocol == ObdProtocol.ISO9141) return lines.map { line ->
            val bytes = hex(line) ?: return null
            if (bytes.size !in 5..11 || bytes[0] and 15 != 4 || (bytes[0] shr 4) + 1 != bytes.size ||
                bytes[1] != 0xF1 || bytes[2] != target.responseEcu.toInt(16) || bytes.dropLast(1).sum() and 255 != bytes.last()) return null
            bytes.subList(3, bytes.lastIndex)
        }
        val messages = mutableListOf<List<Int>>()
        var pending: MutableList<Int>? = null
        var length = 0
        var sequence = 1
        for (line in lines) {
            val match = Regex("^([0-9A-F]{3})\\s+(.+)$").matchEntire(line) ?: return null
            if (match.groupValues[1] != target.responseEcu) return null
            val bytes = hex(match.groupValues[2]) ?: return null
            if (bytes.size !in 2..8) return null
            when (bytes[0] shr 4) {
                0 -> {
                    if (pending != null) return null
                    val size = bytes[0] and 15
                    if (size !in 1..7 || size > bytes.size - 1) return null
                    messages += bytes.drop(1).take(size)
                }
                1 -> {
                    if (pending != null || bytes.size != 8) return null
                    length = ((bytes[0] and 15) shl 8) or bytes[1]
                    if (length !in 8..4095) return null
                    pending = bytes.drop(2).toMutableList(); sequence = 1
                }
                2 -> {
                    val buffer = pending ?: return null
                    if (bytes[0] and 15 != sequence) return null
                    val remaining = length - buffer.size
                    if (bytes.size - 1 < minOf(7, remaining)) return null
                    buffer.addAll(bytes.drop(1).take(remaining))
                    sequence = (sequence + 1) and 15
                    if (buffer.size == length) { messages += buffer.toList(); pending = null }
                }
                else -> return null
            }
        }
        return if (pending == null) messages else null
    }
}
