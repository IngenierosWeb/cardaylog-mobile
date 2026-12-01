package com.ingenierosweb.jumper.domain

data class Reading(val key: String, val value: Double, val unit: String, val elapsedMs: Long)
object EngineProtocol {
    val signals: List<SignalDefinition> = EngineSignalCatalog.signals
    val commands: List<String> = signals.map { it.command }.distinct()
    val initialization = listOf("ATZ", "ATE0", "ATL0", "ATS1", "ATH1", "ATAT2", "ATSP5", "ATSH8110F1", "1081")
    private val definitions = signals.groupBy { it.command }
    private val hexByte = Regex("[0-9a-fA-F]{2}")
    private val whitespace = Regex("\\s+")
    private fun normalize(command: String): String? = when {
        command in commands -> command
        command.endsWith("1") && command.dropLast(1) in commands -> command.dropLast(1)
        else -> null
    }
    fun isAllowed(command: String): Boolean =
        command in initialization || command in listOf("ATI", "AT@1", "ATRV", "3E") || normalize(command) != null

    private fun frames(response: String): Sequence<List<Int>> =
        response.replace('>', '\n').splitToSequence('\r', '\n').mapNotNull { line ->
            val tokens = line.trim().split(whitespace)
            if (tokens.size < 7 || tokens.any { !hexByte.matches(it) }) return@mapNotNull null
            val bytes = tokens.map { it.toInt(16) }
            val length = bytes[0] and 0x3f
            if (bytes[0] and 0xc0 != 0x80 || bytes[1] != 0xf1 || bytes[2] != 0x10 ||
                length < 3 || bytes.size != length + 4 ||
                (bytes.dropLast(1).sum() and 255) != bytes.last()) null else bytes
        }

    fun decode(command: String, response: String, elapsedMs: Long): Reading? =
        decodeAll(command, response, elapsedMs).firstOrNull()

    fun decodeAll(command: String, response: String, elapsedMs: Long): List<Reading> {
        val normalized = normalize(command) ?: return emptyList()
        val pid = normalized.takeLast(2).toInt(16)
        val frame = frames(response).firstOrNull { it[3] == 0x61 && it[4] == pid } ?: return emptyList()
        val data = frame.subList(5, frame.lastIndex)
        return definitions.getValue(normalized).mapNotNull { it.read(data, elapsedMs) }
    }

    fun negativeResponseCode(command: String, response: String): Int? {
        if (normalize(command) == null) return null
        return frames(response).firstOrNull { it.size == 7 && it[3] == 0x7f && it[4] == 0x21 }?.get(5)
    }

    private val liveLabels = mapOf(
        "fuel_injection" to "Consumo por inyección (experimental)",
        "load" to "Carga del motor",
        "throttle" to "Posición de la mariposa",
        "boost" to "Presión absoluta de admisión",
        "atmospheric_pressure" to "Presión atmosférica",
        "battery" to "Tensión informada por la ECU",
        "adapter_voltage" to "Tensión del adaptador OBD",
        "fuel_system_status" to "Estado del sistema de combustible 1",
        "short_fuel_trim" to "Ajuste de combustible a corto plazo (banco 1)",
        "long_fuel_trim" to "Ajuste de combustible a largo plazo (banco 1)",
        "timing_advance" to "Avance de encendido",
        "oxygen_b1s1" to "Sonda de oxígeno 1 (banco 1)",
        "oxygen_b1s2" to "Sonda de oxígeno 2 (banco 1)",
    )

    fun label(key: String): String = StandardSignalDisplay.label(key) ?: liveLabels[key] ?: signals.firstOrNull { it.key == key }?.label ?: key

    fun dictionaryCsv(): String {
        fun cell(text: String) = "\"" + text.replace("\"", "\"\"") + "\""
        val header = "key,label,unit,command,start_byte,length,signed,formula,bits\n"
        return header + signals.joinToString("\n", postfix = "\n") { signal ->
            val bits = signal.bitStates.joinToString(" | ") {
                "mask=0x%02X expected=0x%02X value=%s %s".format(java.util.Locale.ROOT, it.mask, it.expected, it.value, it.label)
            }
            listOf(signal.key, signal.label, signal.unit, signal.command, signal.startByte.toString(),
                signal.length.toString(), signal.signed.toString(), signal.formula, bits).joinToString(",", transform = ::cell)
        }
    }
}
class FuelAccumulator(initialLiters: Double = 0.0, initialCoveredSeconds: Double = 0.0) {
    var liters: Double = initialLiters
        private set
    var coveredSeconds: Double = initialCoveredSeconds
        private set
    private var previous: Reading? = null
    fun breakInterval() { previous = null }
    fun add(reading: Reading) {
        if (reading.key != "fuel" || !reading.value.isFinite() || reading.value < 0) return
        if (previous != null && reading.elapsedMs <= previous!!.elapsedMs) return
        previous?.let {
            val delta = reading.elapsedMs - it.elapsedMs
            if (delta in 1..15_000) {
                liters += (it.value + reading.value) * 0.5 * delta / 3_600_000.0
                coveredSeconds += delta / 1000.0
            }
        }
        previous = reading
    }
}
