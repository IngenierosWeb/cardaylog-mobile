package com.ingenierosweb.jumper.domain

data class ConfirmedPetrolEngine(val displacementCc: Int, val evidence: String) {
    init { require(displacementCc in 500..9000 && evidence.isNotBlank() && evidence.length <= 200) }
}

enum class FuelMethod(val label: String, val priority: Int) {
    MAP("Estimado por MAP · pendiente de calibrar", 1),
    MAF("Estimado por MAF · pendiente de calibrar", 2),
    DIRECT("Caudal comunicado por la ECU", 3)
}
data class FuelSource(val ecu: String, val method: FuelMethod)
data class FuelSelectionUpdate(val reading: Reading? = null, val source: FuelSource? = null, val changed: Boolean = false)

/** Operational stability is not an accuracy calibration. Candidates never feed the trip directly. */
class AutomaticFuelSelection(private val engine: ConfirmedPetrolEngine? = null, private val preferred: FuelSource? = null) {
    private data class Candidate(val firstMs: Long, val last: Reading, val count: Int)
    private val signals = mutableMapOf<String, MutableMap<String, Reading>>()
    private val candidates = mutableMapOf<FuelSource, Candidate>()
    var active: FuelSource? = null
        private set
    private var interrupted = false
    private var lastPublishedMs: Long? = null

    fun unavailable(ecu: String, key: String): Boolean {
        val methods = when (key) {
            "fuel" -> setOf(FuelMethod.DIRECT)
            "maf" -> setOf(FuelMethod.MAF)
            "rpm", "boost", "intake" -> setOf(FuelMethod.MAP)
            else -> emptySet()
        }
        candidates.keys.filter { it.ecu == ecu && it.method in methods }.forEach(candidates::remove)
        signals[ecu]?.remove(key)
        val affectsActive = active?.let { it.ecu == ecu && it.method in methods } == true
        if (affectsActive) interrupted = true
        return affectsActive
    }

    fun add(ecu: String, reading: Reading): FuelSelectionUpdate {
        if (ecu.isBlank() || reading.elapsedMs < 0) return FuelSelectionUpdate(source = active)
        val values = signals.getOrPut(ecu) { mutableMapOf() }
        if (values[reading.key]?.let { it.elapsedMs >= reading.elapsedMs } == true) return FuelSelectionUpdate(source = active)
        values[reading.key] = reading
        fun fresh(key: String, unit: String, range: ClosedFloatingPointRange<Double>, ageMs: Long = 3000): Double? =
            values[key]?.takeIf { it.unit == unit && it.value.isFinite() && it.value in range &&
                reading.elapsedMs - it.elapsedMs in 0L..ageMs }?.value
        val method = when (reading.key) {
            "fuel" -> FuelMethod.DIRECT
            "maf" -> FuelMethod.MAF
            "boost" -> FuelMethod.MAP
            else -> return FuelSelectionUpdate(source = active)
        }
        val source = FuelSource(ecu, method)
        val rate = when (method) {
            FuelMethod.DIRECT -> fresh("fuel", "l/h", 0.0..200.0)
            FuelMethod.MAF -> if (engine != null) fresh("maf", "g/s", 0.0..600.0)?.let { it * 3600 / (14.7 * 745.0) } else null
            FuelMethod.MAP -> if (engine != null) {
                val rpm = fresh("rpm", "rpm", 0.0..8000.0)
                val map = fresh("boost", "mbar abs", 100.0..1100.0)
                val intake = fresh("intake", "°C", -40.0..100.0, 15_000)
                if (rpm != null && map != null && intake != null)
                    // Four-stroke ideal gas estimate; fixed VE 0.85, no inferred fuel cut.
                    map * 100 * (engine.displacementCc / 1_000_000.0) * rpm * 30 * 0.85 /
                        (287.05 * (intake + 273.15)) * 1000 / (14.7 * 745.0)
                else null
            } else null
        }?.takeIf { it.isFinite() && it in 0.0..200.0 }
        if (rate == null) {
            candidates.remove(source)
            if (source == active) interrupted = true
            return FuelSelectionUpdate(source = active)
        }
        val sample = Reading("fuel", rate, "l/h", reading.elapsedMs)
        val old = candidates[source]
        candidates[source] = if (old != null && sample.elapsedMs - old.last.elapsedMs in 1L..5000L)
            Candidate(old.firstMs, sample, old.count + 1) else Candidate(sample.elapsedMs, sample, 1)
        val valid = candidates.filter { (_, c) -> c.count >= 5 && c.last.elapsedMs - c.firstMs >= 4000 &&
            sample.elapsedMs - c.last.elapsedMs in 0L..5000L }
        val current = active
        val best = valid.keys.maxWithOrNull(compareBy<FuelSource> { it.method.priority }
            .thenBy { it == current }.thenBy { it == preferred }.thenByDescending { it.ecu })
        // Never publish a held sample when another candidate's response arrives.
        if (best != source) return FuelSelectionUpdate(source = active)
        val changed = active != source || interrupted || lastPublishedMs?.let { sample.elapsedMs - it > 5000 } == true
        active = source
        interrupted = false
        lastPublishedMs = sample.elapsedMs
        return FuelSelectionUpdate(sample, source, changed)
    }
}
