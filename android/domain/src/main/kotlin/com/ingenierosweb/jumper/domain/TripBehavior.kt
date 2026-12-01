package com.ingenierosweb.jumper.domain

data class ObservedSignal(val min: Double, val max: Double, val average: Double, val samples: Int)

data class TripBehavior(
    val rpm: ObservedSignal?,
    val coolant: ObservedSignal?,
    val ecuVoltage: ObservedSignal?,
    val adapterVoltage: ObservedSignal?,
    val shortFuelTrim: ObservedSignal?,
    val longFuelTrim: ObservedSignal?,
    val rpmCoveredSeconds: Double,
    val belowIdleEpisodes: Int,
    val belowIdleSeconds: Double,
)

/** Summarizes the original readings in capture order with constant memory. */
class TripBehaviorAccumulator {
    companion object {
        const val BELOW_IDLE_RPM = 500.0
        const val MAX_GAP_MS = 5_000L
        const val MIN_WARM_COOLANT_C = 80.0
        const val MAX_TRIM_CONTEXT_AGE_MS = 15_000L
    }

    private class Signal {
        var latest: Reading? = null
            private set
        private var min = Double.POSITIVE_INFINITY
        private var max = Double.NEGATIVE_INFINITY
        private var sum = 0.0
        private var samples = 0

        fun add(reading: Reading) {
            if (latest?.elapsedMs == reading.elapsedMs) return
            latest = reading
            min = minOf(min, reading.value)
            max = maxOf(max, reading.value)
            sum += reading.value
            samples++
        }

        fun snapshot(): ObservedSignal? =
            if (samples == 0) null else ObservedSignal(min, max, sum / samples, samples)
    }

    private val rpm = Signal()
    private val coolant = Signal()
    private val ecuVoltage = Signal()
    private val adapterVoltage = Signal()
    private val shortFuelTrim = Signal()
    private val longFuelTrim = Signal()
    private var fuelSystemStatus: Reading? = null
    private var lastElapsedMs = 0L
    private var rpmCoveredMs = 0L
    private var belowIdleEpisodes = 0
    private var belowIdleMs = 0L

    fun add(reading: Reading) {
        if (!reading.value.isFinite() || reading.elapsedMs < lastElapsedMs) return
        lastElapsedMs = reading.elapsedMs
        when (reading.key) {
            "rpm" -> if (reading.unit == "rpm" && reading.value >= 0.0) addRpm(reading)
            "coolant" -> if (reading.unit == "°C") coolant.add(reading)
            "battery" -> if (reading.unit == "V" && reading.value > 0.0) ecuVoltage.add(reading)
            "adapter_voltage" -> if (reading.unit == "V" && reading.value > 0.0) adapterVoltage.add(reading)
            "fuel_system_status" -> if (reading.unit == "código") fuelSystemStatus = reading
            "short_fuel_trim" -> if (reading.unit == "%" && warmClosedLoop(reading.elapsedMs)) shortFuelTrim.add(reading)
            "long_fuel_trim" -> if (reading.unit == "%" && warmClosedLoop(reading.elapsedMs)) longFuelTrim.add(reading)
        }
    }

    fun snapshot(): TripBehavior? {
        if (rpm.latest == null && coolant.latest == null && ecuVoltage.latest == null && adapterVoltage.latest == null) return null
        return TripBehavior(
            rpm = rpm.snapshot(), coolant = coolant.snapshot(), ecuVoltage = ecuVoltage.snapshot(),
            adapterVoltage = adapterVoltage.snapshot(), shortFuelTrim = shortFuelTrim.snapshot(), longFuelTrim = longFuelTrim.snapshot(),
            rpmCoveredSeconds = rpmCoveredMs / 1000.0, belowIdleEpisodes = belowIdleEpisodes, belowIdleSeconds = belowIdleMs / 1000.0,
        )
    }

    private fun addRpm(reading: Reading) {
        val previous = rpm.latest
        if (previous?.elapsedMs == reading.elapsedMs) return
        rpm.add(reading)
        val interval = previous?.let { reading.elapsedMs - it.elapsedMs }?.takeIf { it in 1..MAX_GAP_MS }
        if (interval != null) rpmCoveredMs += interval
        if (isBelowIdle(reading)) {
            if (interval != null && isBelowIdle(previous)) belowIdleMs += interval
            else belowIdleEpisodes++
        }
    }

    private fun isBelowIdle(reading: Reading) = reading.value > 0.0 && reading.value < BELOW_IDLE_RPM

    private fun warmClosedLoop(nowMs: Long): Boolean =
        rpm.latest?.takeIf { nowMs - it.elapsedMs <= MAX_GAP_MS }?.let { it.value > 0.0 } == true &&
            coolant.latest?.takeIf { nowMs - it.elapsedMs <= MAX_TRIM_CONTEXT_AGE_MS }?.let { it.value >= MIN_WARM_COOLANT_C } == true &&
            fuelSystemStatus?.takeIf { nowMs - it.elapsedMs <= MAX_TRIM_CONTEXT_AGE_MS }?.value ==
            StandardObdProtocol.NORMAL_CLOSED_LOOP.toDouble()
}
