package com.ingenierosweb.jumper.domain

/** Ford CAN GDS2003 §2.2.2.7.8: 18/58, SAE two-byte DTC + Ford/KWP status, not UDS.
 * https://www.rx8club.com/attachments/new-member-forum-197/reading-controlling-ecu-pids-s1-canbus-275838/rx8_version_ford_diagnostics_part1_v2003-290433d1723641809 */
object FordIpcFaultProtocol {
    const val storedCommand = "1800FF00"
    const val supportedCommand = "1801FF00"
    val commands = setOf(storedCommand, supportedCommand)
    fun shouldReadSupported(read: FordModuleRead): Boolean = read.command == storedCommand &&
        (read.status == FaultStatus.NO_DATA || read.status == FaultStatus.UNSUPPORTED && read.negativeResponseCode == 0x12)

    internal fun decode(command: String, payloads: List<List<Int>>, raw: String): FordModuleRead {
        fun result(status: FaultStatus, message: String, responded: Boolean = false, nrc: Int? = null) =
            FordModuleRead(command, status, message = message, rawResponse = raw, ecuResponded = responded, negativeResponseCode = nrc)
        val finals = payloads.filterNot { it == listOf(0x7F, 0x18, 0x78) }
        if (finals.isEmpty()) return result(FaultStatus.ERROR, "El cuadro sigue preparando la lista", true, 0x78)
        val bytes = finals.singleOrNull() ?: return result(FaultStatus.ERROR, "Respuestas de lista contradictorias")
        if (bytes.size == 3 && bytes.take(2) == listOf(0x7F, 0x18)) {
            val nrc = bytes[2]
            return result(if (nrc in setOf(0x11, 0x12, 0x31)) FaultStatus.UNSUPPORTED else FaultStatus.ERROR,
                "El cuadro no entregó la lista: respuesta 0x%02X".format(nrc), true, nrc)
        }
        if (bytes.size < 2 || bytes[0] != 0x58 || (bytes.size - 2) % 3 != 0)
            return result(FaultStatus.ERROR, "Lista del cuadro incompleta")
        val records = bytes.drop(2).chunked(3)
        if (bytes[1] != minOf(records.size, 255) || records.any { it.take(2) == listOf(0, 0) } ||
            records.map { it.take(2) }.distinct().size != records.size || records.any { it[2] and 15 !in setOf(0, 15) })
            return result(FaultStatus.ERROR, "Contador, códigos o estados de la lista no válidos")
        if (command == supportedCommand && records.any { it[2] and 15 == 15 })
            return result(FaultStatus.UNSUPPORTED, "Se recibieron códigos compatibles sin estados utilizables; no acreditan averías almacenadas", true)
        if (command == storedCommand && records.any { it[2] and 15 == 0 && (it[2] shr 5) and 3 !in setOf(1, 3) })
            return result(FaultStatus.ERROR, "La lista de almacenados contiene estados incompatibles")
        val stored = if (command == supportedCommand) records.filter { (it[2] shr 5) and 3 in setOf(1, 3) } else records
        val codes = stored.map { (a, b, status) ->
            val code = "${"PCBU"[a shr 6]}${(a shr 4) and 3}%01X%02X".format(a and 15, b)
            val state = when {
                status and 15 == 15 -> "estado no disponible"
                status and 0x60 == 0x60 -> "presente en la consulta"
                else -> "no presente en la consulta"
            }
            FaultCode(code, "728", "Almacenado · $state · estado Ford 0x%02X".format(status),
                rawDtc = "%02X%02X".format(a, b), statusByte = status, sourceCommand = command)
        }
        return FordModuleRead(command, FaultStatus.OK, faultCount = codes.size, codes = codes,
            message = "Lista leída: ${codes.size} códigos almacenados" +
                if (command == supportedCommand) " · filtrados de ${records.size} definiciones compatibles" else "",
            rawResponse = raw, ecuResponded = true)
    }
}
