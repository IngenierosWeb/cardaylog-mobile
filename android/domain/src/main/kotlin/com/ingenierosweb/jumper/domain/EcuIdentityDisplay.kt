package com.ingenierosweb.jumper.domain

data class EcuDisplayIdentity(val name: String, val evidence: String)

/** Display provenance stays separate from the original identification fields. */
object EcuIdentityDisplay {
    fun describe(vehicle: Vehicle?, report: EcuIdentificationReport?, ecu: String): EcuDisplayIdentity {
        val fields = report?.fields.orEmpty().filter { it.ecu.equals(ecu, ignoreCase = true) }
        val name = fields.firstOrNull { it.key == "system_name" && it.command.equals("22F197", true) && it.value.isNotBlank() }
            ?: fields.firstOrNull { it.key == "ecu_name" && it.command.equals("090A", true) && it.value.isNotBlank() }
        if (name != null) return EcuDisplayIdentity(name.value, "Nombre recibido de la centralita · ${name.command}")
        val calibration = fields.firstOrNull { it.key == "calibration_id" && it.command.equals("0904", true) && it.value.isNotBlank() }
        if (calibration != null) {
            if (vehicle?.make.equals("Ford", true) && vehicle?.model?.contains("Fiesta", true) == true &&
                ecu.equals("7E8", true) && calibration.value.equals("F14E203H4VA", true)) {
                return EcuDisplayIdentity("Motor · PCM Ford", "Perfil reconocido por calibración F14E203H4VA. Referencia contrastada en el expediente físico Ford Fiesta V; no identifica las otras centralitas.")
            }
            return EcuDisplayIdentity("Centralita · ${calibration.value}", "Identificada por su calibración; función pendiente de confirmar.")
        }
        return EcuDisplayIdentity("Centralita sin identificar", "La dirección de respuesta no determina la función del módulo.")
    }
}
