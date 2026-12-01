package com.ingenierosweb.jumper.domain

/** JTDM10 read-only selection generated from the local Multiecuscan parameter CSV.
 * Byte positions are one-based within data following 61/PID; numeric formulas are preserved verbatim.
 * Overlapping multi-state flags are excluded because their precedence is not documented.
 * A definition documents the profile; availability on this ECU still requires a positive response.
 */
data class BitState(val mask: Int, val expected: Int, val value: Double, val label: String)
data class SignalDefinition(
    val key: String, val label: String, val unit: String, val command: String,
    val startByte: Int, val length: Int, val signed: Boolean = false,
    val multiplier: Double = 1.0, val offset: Double = 0.0, val divisor: Double = 1.0,
    val formula: String = "", val bitStates: List<BitState> = emptyList(),
) {
    internal fun read(data: List<Int>, elapsedMs: Long): Reading? {
        val start = startByte - 1
        if (start < 0 || length !in 1..4 || data.size < start + length) return null
        var raw = 0L
        for (i in start until start + length) raw = (raw shl 8) or data[i].toLong()
        val value = if (bitStates.isNotEmpty()) {
            bitStates.firstOrNull { (raw.toInt() and it.mask) == it.expected }?.value ?: return null
        } else {
            if (signed && (raw and (1L shl (length * 8 - 1))) != 0L) raw -= 1L shl (length * 8)
            (raw * multiplier + offset) / divisor
        }
        return Reading(key, value, unit, elapsedMs)
    }
}

internal object EngineSignalCatalog {
    val signals = listOf(
        SignalDefinition("rpm", "Revoluciones del motor", "rpm", "2130", 1, 2, false, 0.25, 0.0, 1.0, "(uint16_BE * 0.25 + (0)) / 1"),
        SignalDefinition("speed", "Velocidad del vehículo", "km/h", "2131", 1, 2, false, 0.078125, 0.0, 10.0, "(uint16_BE * 0.078125 + (0)) / 10"),
        SignalDefinition("fuel", "Consumo de combustible", "l/h", "2142", 1, 2, false, 4.0, 0.0, 10000.0, "(uint16_BE * 4 + (0)) / 10000"),
        SignalDefinition("coolant", "Temperatura del refrigerante", "°C", "2150", 1, 2, false, 2.0, -4000.0, 100.0, "(uint16_BE * 2 + (-4000)) / 100"),
        SignalDefinition("battery", "Tensión de la batería", "V", "21BD", 1, 2, false, 0.5, 0.0, 1000.0, "(uint16_BE * 0.5 + (0)) / 1000"),
        SignalDefinition("boost", "Presión de sobrealimentación", "mbar abs", "2159", 1, 2, false, 1.0, 0.0, 1.0, "(uint16_BE * 1 + (0)) / 1"),
        SignalDefinition("rail", "Presión de combustible", "bar", "21A0", 1, 2, false, 5.0, 0.0, 100.0, "(uint16_BE * 5 + (0)) / 100"),
        SignalDefinition("rail_target", "Presión de combustible objetivo", "bar", "21A2", 1, 2, false, 5.0, 0.0, 100.0, "(uint16_BE * 5 + (0)) / 100"),
        SignalDefinition("intake", "Temperatura del aire de admisión", "°C", "2152", 1, 2, false, 2.0, -4000.0, 100.0, "(uint16_BE * 2 + (-4000)) / 100"),
        SignalDefinition("fuel_temperature", "Temperatura del combustible", "°C", "2175", 1, 2, false, 2.0, -4000.0, 100.0, "(uint16_BE * 2 + (-4000)) / 100"),
        SignalDefinition("odometer", "Odómetro de la ECU", "km", "2103", 1, 3, false, 1.0, 0.0, 10.0, "(uint24_BE * 1 + (0)) / 10"),
        SignalDefinition("injector_correction_1", "Corrección del inyector 1", "mm³/i", "2121", 1, 2, true, 1.0, 0.0, 100.0, "(int16_BE * 1 + (0)) / 100"),
        SignalDefinition("injector_correction_2", "Corrección del inyector 2", "mm³/i", "2122", 1, 2, true, 1.0, 0.0, 100.0, "(int16_BE * 1 + (0)) / 100"),
        SignalDefinition("injector_correction_3", "Corrección del inyector 3", "mm³/i", "2123", 1, 2, true, 1.0, 0.0, 100.0, "(int16_BE * 1 + (0)) / 100"),
        SignalDefinition("injector_correction_4", "Corrección del inyector 4", "mm³/i", "2124", 1, 2, true, 1.0, 0.0, 100.0, "(int16_BE * 1 + (0)) / 100"),
        SignalDefinition("injection_total", "Cantidad total inyectada", "mm³/i", "2167", 1, 2, false, 3.0, 0.0, 1000.0, "(uint16_BE * 3 + (0)) / 1000"),
        SignalDefinition("injection_requested", "Cantidad de combustible solicitada", "mm³/i", "2166", 1, 2, false, 3.0, 0.0, 1000.0, "(uint16_BE * 3 + (0)) / 1000"),
        SignalDefinition("injection_main", "Cantidad de inyección principal", "mm³/i", "2160", 1, 2, false, 3.0, 0.0, 1000.0, "(uint16_BE * 3 + (0)) / 1000"),
        SignalDefinition("injection_advance", "Avance de inyección principal", "deg.", "216E", 1, 2, true, 16.0, 0.0, 1000.0, "(int16_BE * 16 + (0)) / 1000"),
        SignalDefinition("injection_duration", "Tiempo de inyección principal", "ms", "2168", 1, 2, false, 1.0, 0.0, 1000.0, "(uint16_BE * 1 + (0)) / 1000"),
        SignalDefinition("maf", "Masa de aire medida", "mg/i", "215B", 1, 2, false, 5.0, -2000.0, 10.0, "(uint16_BE * 5 + (-2000)) / 10"),
        SignalDefinition("maf_pulse", "Duración de señal del caudalímetro", "ms", "215D", 1, 2, false, 1.0, 0.0, 1000.0, "(uint16_BE * 1 + (0)) / 1000"),
        SignalDefinition("maf_temperature", "Temperatura del aire en el caudalímetro", "°C", "215E", 1, 2, false, 2.0, -4000.0, 100.0, "(uint16_BE * 2 + (-4000)) / 100"),
        SignalDefinition("intake_sensor_voltage", "Sensor de temperatura de admisión", "mV", "2153", 1, 2, false, 1.0, 0.0, 10.0, "(uint16_BE * 1 + (0)) / 10"),
        SignalDefinition("atmospheric_pressure", "Presión atmosférica", "mbar", "21B1", 1, 2, false, 1.0, 0.0, 1.0, "(uint16_BE * 1 + (0)) / 1"),
        SignalDefinition("boost_sensor_voltage", "Sensor de sobrealimentación", "mV", "215A", 1, 2, false, 1.0, 0.0, 10.0, "(uint16_BE * 1 + (0)) / 10"),
        SignalDefinition("egr", "Apertura de EGR", "%", "21A8", 1, 2, false, 1.525902, 0.0, 1000.0, "(uint16_BE * 1.525902 + (0)) / 1000"),
        SignalDefinition("fuel_temperature_sensor_voltage", "Sensor de temperatura de combustible", "mV", "2176", 1, 2, false, 1.0, 0.0, 10.0, "(uint16_BE * 1 + (0)) / 10"),
        SignalDefinition("rail_regulator", "Apertura del regulador de presión", "%", "21A3", 1, 2, false, 1.525902, 0.0, 1000.0, "(uint16_BE * 1.525902 + (0)) / 1000"),
        SignalDefinition("rail_regulator_current", "Corriente del regulador de presión", "mA", "21A4", 1, 2, false, 1.0, 0.0, 1.0, "(uint16_BE * 1 + (0)) / 1"),
        SignalDefinition("rail_sensor_voltage", "Sensor de presión de combustible", "mV", "21A1", 1, 2, false, 1.0, 0.0, 10.0, "(uint16_BE * 1 + (0)) / 10"),
        SignalDefinition("fuel_level", "Nivel de combustible medido", "%", "2143", 1, 2, false, 1.525902, 0.0, 1000.0, "(uint16_BE * 1.525902 + (0)) / 1000"),
        SignalDefinition("oil_level", "Nivel de aceite del motor", "%", "21AB", 1, 2, false, 0.1525902, 0.0, 100.0, "(uint16_BE * 0.1525902 + (0)) / 100"),
        SignalDefinition("pedal", "Posición del acelerador", "%", "213E", 1, 2, false, 0.1525902, 0.0, 100.0, "(uint16_BE * 0.1525902 + (0)) / 100"),
        SignalDefinition("pedal_sensor_1", "Sensor del acelerador 1", "mV", "213F", 1, 2, false, 1.0, 0.0, 10.0, "(uint16_BE * 1 + (0)) / 10"),
        SignalDefinition("pedal_sensor_2", "Sensor del acelerador 2", "mV", "2140", 1, 2, false, 1.0, 0.0, 10.0, "(uint16_BE * 1 + (0)) / 10"),
        SignalDefinition("ac_pressure", "Presión del aire acondicionado", "mbar", "214D", 1, 2, false, 10.0, 0.0, 1.0, "(uint16_BE * 10 + (0)) / 1"),
        SignalDefinition("injector_voltage", "Tensión de los inyectores", "V", "21B8", 1, 2, false, 1.0, 0.0, 1000.0, "(uint16_BE * 1 + (0)) / 1000"),
        SignalDefinition("oil_consumed", "Consumo de aceite calculado", "mg", "21E3", 1, 2, false, 8.0, 0.0, 1.0, "(uint16_BE * 8 + (0)) / 1"),
        SignalDefinition("oil_remaining", "Residuo de aceite calculado", "mg", "21E5", 1, 2, false, 8.0, 0.0, 1.0, "(uint16_BE * 8 + (0)) / 1"),
        SignalDefinition("oil_change_distance", "Distancia desde cambio de aceite", "km", "21E4", 1, 2, false, 4.0, 0.0, 1.0, "(uint16_BE * 4 + (0)) / 1"),
        SignalDefinition("brake_pedal", "Pedal de freno", "estado", "213D", 1, 1, bitStates = listOf(BitState(0x10, 0x10, 1.0, "Pressed"), BitState(0x10, 0x00, 0.0, "Released"))),
        SignalDefinition("clutch_pedal", "Pedal de embrague", "estado", "213D", 1, 1, bitStates = listOf(BitState(0x01, 0x01, 1.0, "Pressed"), BitState(0x01, 0x00, 0.0, "Released"))),
        SignalDefinition("cooling_fan_1", "Ventilador de refrigeración 1", "estado", "214E", 2, 1, bitStates = listOf(BitState(0x02, 0x02, 1.0, "ON"), BitState(0x02, 0x00, 0.0, "OFF"))),
        SignalDefinition("cooling_fan_2", "Ventilador de refrigeración 2", "estado", "214E", 2, 1, bitStates = listOf(BitState(0x04, 0x04, 1.0, "ON"), BitState(0x04, 0x00, 0.0, "OFF"))),
        SignalDefinition("gear", "Marcha engranada", "marcha", "2149", 1, 1, bitStates = listOf(BitState(0xFF, 0x00, 0.0, "None/Neutral"), BitState(0xFF, 0x01, 1.0, "First/Reverse"), BitState(0xFF, 0x02, 2.0, "Second"), BitState(0xFF, 0x03, 3.0, "Third"), BitState(0xFF, 0x04, 4.0, "Fourth"), BitState(0xFF, 0x05, 5.0, "Fifth"), BitState(0xFF, 0x06, 6.0, "Sixth"), BitState(0xFF, 0xFF, -1.0, "Reverse"))),
    )
}
