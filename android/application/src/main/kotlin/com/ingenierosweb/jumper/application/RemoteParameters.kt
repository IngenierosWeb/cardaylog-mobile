package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.Reading

data class RemoteSessionToken(val generation: Long, val vehicleId: String, val vin: String,
    val ecu: String?, val protocol: String, val dialect: String?)
data class RemoteParameter(val key: String, val unit: String, val inputUnit: String, val factor: Double = 1.0)
data class RemoteValue(val value: Double, val unit: String, val elapsedMs: Long)
data class RemoteControlState(val enabled: Boolean = false, val detail: String = "Control remoto desactivado",
    val active: String? = null, val history: List<String> = emptyList())

object RemoteDeadline {
    /** Anchor to request send time, conservatively charging the full network round trip. */
    fun fromServer(requestSentMs: Long, serverNowMs: Long, serverUntilMs: Long, maximumMs: Long): Long =
        requestSentMs + if (serverUntilMs <= serverNowMs) 0 else (serverUntilMs-serverNowMs).coerceAtMost(maximumMs)
}

object RemoteParameters {
    val catalog = mapOf(
        "engine.rpm" to RemoteParameter("rpm", "rpm", "rpm"),
        "vehicle.speed" to RemoteParameter("speed", "km/h", "km/h"),
        "engine.coolant_temperature" to RemoteParameter("coolant", "degC", "°C"),
        "engine.intake_air_temperature" to RemoteParameter("intake", "degC", "°C"),
        "engine.intake_manifold_pressure" to RemoteParameter("boost", "kPa", "mbar abs", 0.1),
        "engine.mass_air_flow" to RemoteParameter("maf", "g/s", "g/s"),
        "engine.load" to RemoteParameter("load", "%", "%"),
        "engine.throttle_position" to RemoteParameter("throttle", "%", "%"),
        "engine.fuel_rate" to RemoteParameter("fuel", "L/h", "l/h"),
        "engine.short_term_fuel_trim" to RemoteParameter("short_fuel_trim", "%", "%"),
        "engine.long_term_fuel_trim" to RemoteParameter("long_fuel_trim", "%", "%"),
        "engine.control_module_voltage" to RemoteParameter("battery", "V", "V"),
        "adapter.voltage" to RemoteParameter("adapter_voltage", "V", "V"),
    )
    fun select(parameter: String, reading: Reading?, nowMs: Long, maxAgeMs: Long): RemoteValue? {
        val spec = catalog[parameter] ?: return null
        val sample = reading ?: return null
        if (sample.key != spec.key || sample.unit != spec.inputUnit || !sample.value.isFinite() ||
            sample.elapsedMs > nowMs || nowMs - sample.elapsedMs !in 0..maxAgeMs) return null
        return RemoteValue(sample.value * spec.factor, spec.unit, sample.elapsedMs)
    }
}
