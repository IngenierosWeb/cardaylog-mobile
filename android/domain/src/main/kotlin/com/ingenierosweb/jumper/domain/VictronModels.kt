package com.ingenierosweb.jumper.domain

enum class VictronDeviceKind(val recordType: Int, val label: String) {
    SMART_SHUNT(2, "SmartShunt"), SMART_SOLAR(1, "SmartSolar")
}

data class VictronDevice(val address: String, val name: String, val kind: VictronDeviceKind)

data class VictronMeasurements(
    val kind: VictronDeviceKind,
    val counter: Int,
    val modelId: Int,
    val batteryVoltageV: Double? = null,
    val batteryCurrentA: Double? = null,
    val stateOfChargePercent: Double? = null,
    val consumedAh: Double? = null,
    val remainingMinutes: Int? = null,
    val alarmReason: Int? = null,
    val auxiliaryMode: Int? = null,
    val auxiliaryVoltageV: Double? = null,
    val midpointVoltageV: Double? = null,
    val temperatureC: Double? = null,
    val deviceState: Int? = null,
    val chargerError: Int? = null,
    val yieldTodayKwh: Double? = null,
    val solarPowerW: Int? = null,
    val loadCurrentA: Double? = null,
    val rawPayloadHex: String? = null,
) {
    /** Derived from simultaneous decoded battery voltage/current, not a separate device register. */
    val batteryPowerW: Double? get() = batteryVoltageV?.let { voltage -> batteryCurrentA?.let { voltage * it } }?.takeIf { it.isFinite() }
}

data class VictronReading(
    val device: VictronDevice,
    val receivedEpochMs: Long,
    val rssiDbm: Int,
    val measurements: VictronMeasurements,
)
