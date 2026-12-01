package com.ingenierosweb.jumper.domain

object StandardObdProtocol {
    val liveCommands = listOf("010C", "010D", "0105", "0103", "0106", "0107", "0104", "010F", "010B", "0110",
        "0111", "010E", "0113", "0114", "0115", "011C", "0121", "0133", "012F", "0142", "015E")
    val supportCommands = (0..0xC0 step 0x20).map { "01%02X".format(it) }
    internal const val NORMAL_CLOSED_LOOP = 0x02
    private val fuelSystemStates = setOf(0x01, NORMAL_CLOSED_LOOP, 0x04, 0x08, 0x10)
    private val adapterVoltage = Regex("([0-9]{1,2}(?:\\.[0-9]+)?)\\s*V")
    fun initialization(protocol: ObdProtocol): List<String> = listOf("ATZ", "ATE0", "ATL0", "ATS1", "ATH1", "ATAT2", protocol.command) +
        if (protocol == ObdProtocol.AUTO) emptyList() else listOf(protocol.header)
    private fun normalized(command: String) = command.uppercase(java.util.Locale.ROOT).replace(" ", "")
    fun isAllowed(command: String): Boolean {
        val c = normalized(command)
        return c in liveCommands || c in supportCommands || c in listOf("0101", "0902", "03", "07", "0A", "ATI", "AT@1", "ATRV", "ATDPN") ||
            ObdProtocol.entries.any { c in initialization(it) }
    }
    private fun positive(command: String, response: String): List<ObdMessage> {
        val c = normalized(command)
        if (!isAllowed(c) || c.startsWith("AT") || c.length !in listOf(2, 4)) return emptyList()
        val service = c.take(2).toIntOrNull(16)?.plus(0x40) ?: return emptyList()
        val pid = c.drop(2).takeIf { it.isNotEmpty() }?.toIntOrNull(16)
        return StandardObdFrames.parse(response).messages.filter { it.bytes.firstOrNull() == service && (pid == null || it.bytes.getOrNull(1) == pid) }
    }
    fun matches(command: String, response: String): Boolean {
        val c = normalized(command)
        if (!isAllowed(c)) return false
        val lines = response.replace('>', '\n').split('\r', '\n').map { it.trim().uppercase(java.util.Locale.ROOT) }.filter { it.isNotEmpty() }
        if (lines.any { it.matches(Regex("AT[A-Z0-9@ ]+")) && normalized(it) != c }) return false
        if (lines.any { it in terminalFailures }) return true
        return when (c) {
            "ATI", "ATZ" -> lines.any { it.matches(Regex("(?:ELM327\\b|STN[0-9]+\\b|OPENDIAG\\b).*")) }
            "AT@1" -> lines.any { it.matches(Regex("(?:OBDII TO RS232 INTERPRETER|ELM327\\b.*|STN[0-9]+\\b.*|OPENDIAG\\b.*)")) }
            "ATRV" -> lines.any(adapterVoltage::matches)
            "ATDPN" -> lines.any { it.matches(Regex("A?[0-9A-F]")) }
            else -> if (c.startsWith("AT")) "OK" in lines else positive(c, response).isNotEmpty() ||
                StandardObdFrames.parse(response).messages.any { it.bytes.size == 3 && it.bytes[0] == 0x7F && it.bytes[1] == c.take(2).toIntOrNull(16) }
        }
    }
    private val terminalFailures = setOf("?", "ERROR", "NO DATA", "STOPPED", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT: ERROR", "BUS INIT: ...ERROR", "BUS ERROR", "DATA ERROR", "BUFFER FULL", "LV RESET")
    private fun transportFailed(response: String): Boolean = response.uppercase(java.util.Locale.ROOT).replace('>', '\n').split('\r', '\n').any { it.trim() in terminalFailures - setOf("NO DATA", "?") }
    private fun incomplete(response: String) = transportFailed(response) || StandardObdFrames.parse(response).incomplete
    fun hasData(command: String, response: String): Boolean = !incomplete(response) && positive(command, response).isNotEmpty()

    fun decodeAdapterVoltage(response: String, elapsedMs: Long): Reading? {
        val voltages = response.uppercase(java.util.Locale.ROOT).replace('>', '\n').split('\r', '\n')
            .map(String::trim)
            .filter { it.isNotEmpty() && normalized(it) != "ATRV" }
            .map { line ->
                adapterVoltage.matchEntire(line)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
            }.distinct()
        val voltage = voltages.singleOrNull()?.takeIf { it > 0.0 } ?: return null
        return Reading("adapter_voltage", voltage, "V", elapsedMs)
    }

    fun vins(response: String, expectedEcu: String? = null): Set<String> {
        if (incomplete(response) || response.uppercase(java.util.Locale.ROOT).replace('>', '\n').split('\r', '\n').any { it.trim() in terminalFailures }) return emptySet()
        val result = mutableSetOf<String>()
        for ((_, group) in positive("0902", response).filter { expectedEcu == null || it.ecu == expectedEcu }.groupBy { it.ecu }) {
            for (message in group) {
                val data = message.bytes
                if (data.size == 20 && data[2] == 1) VinIdentity.normalize(data.drop(3).map(Int::toChar).joinToString(""))?.let(result::add)
            }
            // ISO 9141/14230 Mode 09 uses five ordered four-byte records; first has 3 zero fill bytes.
            if (group.size == 5 && group.map { it.bytes.getOrNull(2) } == (1..5).toList() && group.all { it.bytes.size == 7 }) {
                val bytes = group.flatMap { it.bytes.drop(3) }
                if (bytes.take(3).all { it == 0 }) VinIdentity.normalize(bytes.drop(3).map(Int::toChar).joinToString(""))?.let(result::add)
            }
        }
        return result
    }
    /** Responders are transport addresses only; they do not identify a module's function. */
    fun respondingEcus(command: String, response: String): Set<String> =
        if (incomplete(response)) emptySet() else positive(command, response).map { it.ecu }.toSet()

    fun supportedPids(command: String, response: String, expectedEcu: String? = null): Set<Int> {
        if (incomplete(response)) return emptySet()
        val c = normalized(command)
        if (c !in supportCommands) return emptySet()
        val base = c.takeLast(2).toInt(16)
        val messages = positive(c, response).filter { expectedEcu == null || it.ecu == expectedEcu }
        if (expectedEcu != null && messages.map { it.bytes }.distinct().size > 1) return emptySet()
        return messages.filter { it.bytes.size >= 6 }.flatMap { message ->
            (0..31).filter { bit -> message.bytes[2 + bit / 8] and (0x80 shr (bit % 8)) != 0 }.map { base + it + 1 }
        }.toSet()
    }

    fun supportedLiveCommands(supportedPids: Set<Int>): List<String> =
        liveCommands.filter { it.takeLast(2).toInt(16) in supportedPids }

    fun decodeAll(command: String, response: String, elapsedMs: Long, expectedEcu: String? = null): List<Reading> {
        if (incomplete(response)) return emptyList()
        val c = normalized(command)
        if (c !in liveCommands) return emptyList()
        // The default preserves consensus; a selected source still must not contradict itself.
        val messages = positive(c, response).filter { expectedEcu == null || it.ecu == expectedEcu }
        if (expectedEcu != null && messages.map { it.bytes }.distinct().size > 1) return emptyList()
        val readings = messages.mapNotNull { message ->
            val d = message.bytes.drop(2); val a = d.getOrNull(0) ?: return@mapNotNull null
            val b = d.getOrNull(1)
            val spec = when (c) {
                "0103" -> if (b != null && a in fuelSystemStates) Triple("fuel_system_status", a.toDouble(), "código") else null
                "0104" -> Triple("load", a * 100.0 / 255, "%")
                "010C" -> if (b != null) Triple("rpm", (a * 256 + b) / 4.0, "rpm") else null
                "010D" -> Triple("speed", a.toDouble(), "km/h")
                "0105" -> Triple("coolant", a - 40.0, "°C")
                "0106" -> Triple("short_fuel_trim", (a - 128) * 100.0 / 128, "%")
                "0107" -> Triple("long_fuel_trim", (a - 128) * 100.0 / 128, "%")
                "010E" -> Triple("timing_advance", a / 2.0 - 64.0, "°")
                "010F" -> Triple("intake", a - 40.0, "°C")
                "010B" -> Triple("boost", a * 10.0, "mbar abs")
                "0110" -> if (b != null) Triple("maf", (a * 256 + b) / 100.0, "g/s") else null
                "0111" -> Triple("throttle", a * 100.0 / 255, "%")
                "0113" -> Triple("oxygen_sensor_presence", a.toDouble(), "máscara")
                "011C" -> Triple("obd_compliance", a.toDouble(), "código")
                "0121" -> if (b != null) Triple("distance_with_mil", (a * 256 + b).toDouble(), "km") else null
                "0114" -> if (b != null) Triple("oxygen_b1s1", a / 200.0, "V") else null
                "0115" -> if (b != null) Triple("oxygen_b1s2", a / 200.0, "V") else null
                "0133" -> Triple("atmospheric_pressure", a * 10.0, "mbar")
                "012F" -> Triple("fuel_level", a * 100.0 / 255, "%")
                "0142" -> if (b != null && (a != 0 || b != 0)) Triple("battery", (a * 256 + b) / 1000.0, "V") else null
                "015E" -> if (b != null) Triple("fuel", (a * 256 + b) / 20.0, "l/h") else null
                else -> null
            } ?: return@mapNotNull null
            Reading(spec.first, spec.second, spec.third, elapsedMs)
        }.distinct()
        return if (readings.size == 1) readings else emptyList()
    }
    fun monitor(response: String): Pair<Boolean, Int>? {
        if (incomplete(response)) return null
        val values = positive("0101", response).filter { it.bytes.size >= 6 }.map { (it.bytes[2] and 0x80 != 0) to (it.bytes[2] and 0x7F) }
        return if (values.isEmpty()) null else values.any { it.first } to values.sumOf { it.second }
    }
    fun faults(kind: FaultKind, response: String): FaultCategory {
        val parsed = StandardObdFrames.parse(response)
        val positive = positive(kind.command, response)
        val codes = mutableListOf<FaultCode>()
        var invalid = parsed.incomplete || transportFailed(response)
        for (message in positive) {
            val data = message.bytes.drop(1)
            // Headerless ELM formatted responses have no PCI: odd byte count signals CAN count byte.
            val counted = message.can || data.size % 2 == 1
            val count = if (counted) data.firstOrNull() else null
            val pairs = if (counted) data.drop(1) else data
            if (pairs.size % 2 != 0 || (counted && (count == null || pairs.size < count * 2))) { invalid = true; continue }
            val effective = if (counted) pairs.take(count!! * 2) else pairs
            if (counted && pairs.drop(count!! * 2).any { it != 0 }) { invalid = true; continue }
            if (counted && effective.chunked(2).any { it == listOf(0, 0) }) { invalid = true; continue }
            for ((a, b) in effective.chunked(2).map { it[0] to it[1] }) {
                if (a == 0 && b == 0) continue
                val code = "${"PCBU"[a shr 6]}${(a shr 4) and 3}%01X%02X".format(a and 15, b)
                codes += FaultCode(code, message.ecu, descriptions[code] ?: "Descripción específica no disponible")
            }
        }
        val upper = response.uppercase(java.util.Locale.ROOT)
        val status = when {
            invalid -> FaultStatus.ERROR
            positive.isNotEmpty() -> FaultStatus.OK
            parsed.messages.any { it.bytes.size >= 3 && it.bytes[0] == 0x7F && it.bytes[1] == kind.command.toInt(16) && it.bytes[2] in listOf(0x11, 0x12, 0x31) } || "?" in upper -> FaultStatus.UNSUPPORTED
            "NO DATA" in upper -> FaultStatus.NO_DATA
            else -> FaultStatus.ERROR
        }
        return FaultCategory(kind, status, codes.distinct(), if (invalid) "Respuesta incompleta o inválida" else "")
    }
    private val descriptions = mapOf("P0300" to "Fallos de combustión aleatorios o múltiples", "P0301" to "Fallo de combustión en cilindro 1", "P0420" to "Eficiencia del catalizador por debajo del umbral (banco 1)", "P0401" to "Flujo EGR insuficiente", "P0100" to "Circuito del caudalímetro")
}
