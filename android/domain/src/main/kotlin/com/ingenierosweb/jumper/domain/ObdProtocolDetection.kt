package com.ingenierosweb.jumper.domain

enum class ProtocolDetectionStatus { DETECTED, NO_ECU, ADAPTER_UNSUPPORTED, INVALID }

data class ObdProtocolDetectionResult(
    val status: ProtocolDetectionStatus,
    val protocol: ObdProtocol? = null,
    val source: String = "ELM ATSP0 / 0100 / ATDPN",
    val detail: String,
    val dialect: ObdDialect = ObdDialect.CLASSIC,
    val identityOnly: Boolean = false,
)

object ObdProtocolDetection {
    private val noEcu = setOf("NO DATA", "UNABLE TO CONNECT", "BUS INIT: ERROR", "BUS INIT: ...ERROR")
    private val progress = setOf("SEARCHING...", "BUS INIT: OK", "BUS INIT: ...OK")
    private fun lines(response: String) = response.uppercase(java.util.Locale.ROOT).replace('>', '\n')
        .split('\r', '\n').map(String::trim).filter(String::isNotEmpty)

    fun parse(ecuResponse: String, protocolResponse: String): ObdProtocolDetectionResult {
        fun result(status: ProtocolDetectionStatus, detail: String, protocol: ObdProtocol? = null) =
            ObdProtocolDetectionResult(status, protocol, detail = detail)
        val dpn = lines(protocolResponse).filter { it != "ATDPN" }
        if (dpn.size != 1) return result(ProtocolDetectionStatus.INVALID, "Respuesta ATDPN vacía o contradictoria")
        if (dpn.single() in setOf("?", "ERROR"))
            return result(ProtocolDetectionStatus.ADAPTER_UNSUPPORTED, "El adaptador no admite ATDPN; elige un protocolo manual")
        val number = Regex("A?([0-9])").matchEntire(dpn.single())?.groupValues?.get(1)?.toInt()
            ?: return result(ProtocolDetectionStatus.INVALID, "ATDPN no contiene un número de protocolo válido")
        val payload = lines(ecuResponse).filter { it != "0100" && it !in progress }
        if (payload.isNotEmpty() && payload.all { it in noEcu })
            return result(ProtocolDetectionStatus.NO_ECU, "La ECU no respondió a 01 00; no se ha verificado el protocolo")
        if (number == 0) return result(ProtocolDetectionStatus.INVALID, "El adaptador todavía no ha fijado un protocolo")
        if (number in 1..2) return result(ProtocolDetectionStatus.ADAPTER_UNSUPPORTED,
            "El adaptador indicó J1850 ($number); su lectura no está implementada en esta aplicación")
        val protocol = ObdProtocol.entries.singleOrNull { it.command == "ATSP$number" }
            ?: return result(ProtocolDetectionStatus.INVALID, "Protocolo no soportado: $number")
        if (payload.isEmpty()) return result(ProtocolDetectionStatus.INVALID, "Falta una respuesta ECU completa a 01 00")
        val observed = mutableMapOf<String, List<Int>>()
        var positiveSeen = false
        for (line in payload) {
            val parsed = StandardObdFrames.parse(line)
            val message = parsed.messages.singleOrNull()
            if (parsed.incomplete || message == null)
                return result(ProtocolDetectionStatus.INVALID, "Respuesta ECU incompleta, contradictoria o corrupta")
            val positive = message.bytes.size == 6 && message.bytes.take(2) == listOf(0x41, 0x00)
            val negative = message.bytes.size == 3 && message.bytes.take(2) == listOf(0x7F, 0x01)
            if (!positive && !negative)
                return result(ProtocolDetectionStatus.INVALID, "Respuesta ECU incompleta, contradictoria o corrupta")
            val compatible = when {
                message.ecu == "ELM" -> !message.can || number in 6..9
                message.can && message.ecu.length == 3 -> number in setOf(6, 8)
                message.can && message.ecu.length == 8 -> number in setOf(7, 9)
                !message.can -> number in 3..5
                else -> false
            }
            if (!compatible) return result(ProtocolDetectionStatus.INVALID, "La cabecera de la ECU contradice el protocolo indicado por ATDPN")
            if (observed.put(message.ecu, message.bytes)?.let { it != message.bytes } == true)
                return result(ProtocolDetectionStatus.INVALID, "La misma ECU devolvió respuestas 41 00 contradictorias")
            if (positive) positiveSeen = true
        }
        if (!positiveSeen) return result(ProtocolDetectionStatus.INVALID, "Falta una respuesta ECU positiva completa a 01 00")
        return result(ProtocolDetectionStatus.DETECTED, "Respuesta ECU 41 00 verificada · ${protocol.label}", protocol)
    }
}
