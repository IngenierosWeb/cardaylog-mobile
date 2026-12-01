package com.ingenierosweb.jumper.domain

/** Read-only manufacturer request verified against local DCU102 captures; requires explicit profile. */
object Dcu102FaultProtocol {
    private const val command = "1800FF00"
    private val terminalErrors = setOf("?", "ERROR", "NO DATA", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT: ERROR", "BUS INIT: ...ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET")
    fun isAllowed(command: String): Boolean = command == this.command

    private fun frames(response: String): ObdMessages {
        // Manufacturer service 18 is accepted only in checksummed KWP addressed to the tester.
        val lines = response.replace('>', '\n').split('\r', '\n').filter { line ->
            val tokens = line.trim().split(Regex("\\s+"))
            tokens.size >= 5 && tokens.all { it.matches(Regex("[0-9A-Fa-f]{2}")) } &&
                tokens[0].toInt(16) and 0x80 != 0 && tokens[1].equals("F1", true) && tokens[2].equals("10", true)
        }
        return StandardObdFrames.parse(lines.joinToString("\r"))
    }
    private fun terminal(response: String) = response.uppercase(java.util.Locale.ROOT).replace('>', '\n').split('\r', '\n').any { it.trim() in terminalErrors }

    fun matches(command: String, response: String): Boolean {
        if (!isAllowed(command)) return false
        val lines = response.replace('>', '\n').split('\r', '\n').map { it.trim().uppercase(java.util.Locale.ROOT) }
        if (lines.any { it.matches(Regex("AT[A-Z0-9@]+")) }) return false
        if (terminal(response)) return true
        return frames(response).messages.any { it.bytes.firstOrNull() == 0x58 || (it.bytes.size == 3 && it.bytes.take(2) == listOf(0x7F, 0x18)) }
    }

    fun faults(response: String): FaultCategory {
        val parsed = frames(response)
        val messages = parsed.messages.filter { it.bytes.firstOrNull() == 0x58 }
        val codes = mutableListOf<FaultCode>()
        var invalid = parsed.incomplete || terminal(response)
        for (message in messages) {
            val count = message.bytes.getOrNull(1)
            if (count == null || message.bytes.size != 2 + count * 3) { invalid = true; continue }
            for (record in message.bytes.drop(2).chunked(3)) {
                val (a, b, status) = record
                if (a == 0 && b == 0) { invalid = true; continue }
                val code = "${"PCBU"[a shr 6]}${(a shr 4) and 3}%01X%02X".format(a and 15, b)
                val state = when (status and 0x60) {
                    0x60 -> "activo"
                    0x20 -> "memorizado"
                    else -> "estado sin interpretar"
                }
                val description = FaultExplanationCatalog.lookup(code, VehicleProfile.JUMPER_DCU102)?.description ?: when (code) {
                    "P0683" -> "Comunicación con módulo de precalentamiento"
                    "P0504" -> "Correlación de interruptores de freno A/B"
                    else -> "Descripción específica no disponible"
                }
                codes += FaultCode(code, message.ecu, "$description · $state · estado 0x%02X".format(status))
            }
        }
        val status = when {
            invalid -> FaultStatus.ERROR
            messages.isNotEmpty() -> FaultStatus.OK
            parsed.messages.any { it.bytes.size == 3 && it.bytes.take(2) == listOf(0x7F, 0x18) && it.bytes[2] in listOf(0x11, 0x12, 0x31) } -> FaultStatus.UNSUPPORTED
            else -> FaultStatus.ERROR
        }
        return FaultCategory(FaultKind.MANUFACTURER, status, codes.distinct(), if (status == FaultStatus.ERROR) "Respuesta de fabricante incompleta, inválida o con error" else "")
    }
}
