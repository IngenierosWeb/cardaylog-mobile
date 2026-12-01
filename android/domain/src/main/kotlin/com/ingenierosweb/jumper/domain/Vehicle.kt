package com.ingenierosweb.jumper.domain

enum class VehicleProfile { STANDARD, JUMPER_DCU102, FORD_FIESTA_2002 }
enum class EquipmentPresence { UNKNOWN, ABSENT, PRESENT }
enum class HeaterFuelSupply { UNKNOWN, MAIN_TANK, SEPARATE_TANK }
enum class ObdProtocol(val command: String, val label: String) {
    AUTO("ATSP0", "Automático"),
    KWP_FAST("ATSP5", "ISO 14230 rápida"), KWP_SLOW("ATSP4", "ISO 14230 lenta"),
    ISO9141("ATSP3", "ISO 9141"), CAN11_500("ATSP6", "CAN 11 bits · 500 kbit/s"),
    CAN29_500("ATSP7", "CAN 29 bits · 500 kbit/s"), CAN11_250("ATSP8", "CAN 11 bits · 250 kbit/s"),
    CAN29_250("ATSP9", "CAN 29 bits · 250 kbit/s");
    val header: String get() = when (this) {
        AUTO -> error("Detecta el protocolo OBD antes de seleccionar una cabecera")
        CAN11_500, CAN11_250 -> "ATSH7DF"
        CAN29_500, CAN29_250 -> "ATSH18DB33F1"
        ISO9141 -> "ATSH686AF1"
        else -> "ATSHC133F1"
    }
}
data class Vehicle(
    val id: String, val name: String, val vin: String? = null, val make: String = "", val model: String = "",
    val year: String = "", val owned: Boolean = false, val profile: VehicleProfile = VehicleProfile.STANDARD,
    val protocol: ObdProtocol = if (profile == VehicleProfile.FORD_FIESTA_2002) ObdProtocol.CAN11_500 else ObdProtocol.KWP_FAST,
    val heaterPresent: Boolean = false,
    val heaterPresence: EquipmentPresence = if (heaterPresent) EquipmentPresence.PRESENT else EquipmentPresence.UNKNOWN,
    val victronPresence: EquipmentPresence = EquipmentPresence.UNKNOWN,
    val heaterFuelSupply: HeaterFuelSupply = HeaterFuelSupply.UNKNOWN,
) {
    val auxiliaryFuelConsumerPresent: Boolean get() = heaterPresence != EquipmentPresence.ABSENT &&
        (heaterPresent || heaterPresence == EquipmentPresence.PRESENT) && heaterFuelSupply != HeaterFuelSupply.SEPARATE_TANK
}
data class VehicleDraft(
    val name: String, val make: String = "", val model: String = "", val year: String = "", val owned: Boolean = false,
    val profile: VehicleProfile = VehicleProfile.STANDARD,
    val protocol: ObdProtocol = when (profile) {
        VehicleProfile.STANDARD -> ObdProtocol.AUTO
        VehicleProfile.JUMPER_DCU102 -> ObdProtocol.KWP_FAST
        VehicleProfile.FORD_FIESTA_2002 -> ObdProtocol.CAN11_500
    },
    val heaterPresent: Boolean = false,
    val heaterPresence: EquipmentPresence = if (heaterPresent) EquipmentPresence.PRESENT else EquipmentPresence.UNKNOWN,
    val victronPresence: EquipmentPresence = EquipmentPresence.UNKNOWN,
    val heaterFuelSupply: HeaterFuelSupply = HeaterFuelSupply.UNKNOWN,
)
data class VehicleIdentification(val token: String, val vins: Set<String>, val message: String)
object VinIdentity {
    fun requireSingle(vins: Set<String>): String {
        require(vins.size == 1) { if (vins.isEmpty()) "Falta leer el VIN del vehículo" else "Las centralitas devuelven VIN contradictorios" }
        return requireNotNull(normalize(vins.single())) { "El VIN recibido no es válido" }
    }
    fun normalize(vin: String): String? = vin.trim().uppercase(java.util.Locale.ROOT).takeIf {
        it.matches(Regex("[A-HJ-NPR-Z0-9]{17}")) && it.toSet().size > 1
    }
}
enum class FaultKind(val command: String, val label: String) { STORED("03", "Confirmados"), PENDING("07", "Pendientes"), PERMANENT("0A", "Permanentes"), MANUFACTURER("1800FF00", "Motor DCU102 · fabricante"), UDS("1902FF", "Averías UDS") }
enum class FaultStatus { OK, NO_DATA, UNSUPPORTED, ERROR }
data class FaultCode(val code: String, val ecu: String, val description: String,
    val rawDtc: String? = null, val statusByte: Int? = null, val statusAvailability: Int? = null, val sourceCommand: String? = null,
    val dtcFormat: Int? = null)
data class FaultCategory(val kind: FaultKind, val status: FaultStatus, val codes: List<FaultCode>, val message: String = "",
    val ecu: String? = null, val sourceCommand: String? = null, val statusAvailability: Int? = null, val negativeResponseCode: Int? = null)
data class FaultReport(val utc: String, val milOn: Boolean?, val reportedCount: Int?, val categories: List<FaultCategory>)
