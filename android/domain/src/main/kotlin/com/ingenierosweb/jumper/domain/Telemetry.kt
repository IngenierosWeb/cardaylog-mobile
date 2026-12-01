package com.ingenierosweb.jumper.domain

data class Reading(val key: String, val value: Double, val unit: String, val elapsedMs: Long, val label: String? = null)
object EngineProtocol {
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

    fun label(key: String): String = StandardSignalDisplay.label(key) ?: liveLabels[key] ?: key

    fun dictionaryCsv(): String = buildString {
        appendLine("key,label")
        liveLabels.forEach { (key, label) -> appendLine("$key,$label") }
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
