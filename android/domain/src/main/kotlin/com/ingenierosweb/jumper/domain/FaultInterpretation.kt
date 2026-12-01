package com.ingenierosweb.jumper.domain

import java.util.Locale

enum class FaultState { CURRENT, CONFIRMED, PENDING, HISTORY, TEST_INCOMPLETE, UNKNOWN }

data class FaultInterpretation(
    val ecu: String,
    val codeDisplay: String,
    val title: String,
    val state: FaultState,
    val statusLabel: String,
    val explanation: String,
    val priorityLabel: String,
    val nextStep: String,
    val details: List<String>,
)

/** Status meanings and format identifiers follow udsoncan/common/dtc.py; unavailable bits are unknown. */
object FaultInterpreter {
    fun interpret(code: FaultCode, kind: FaultKind, profile: VehicleProfile = VehicleProfile.STANDARD): FaultInterpretation {
        val uds = kind == FaultKind.UDS
        val raw = code.rawDtc?.uppercase(Locale.ROOT)
        val converted = raw?.takeIf { code.dtcFormat in setOf(0, 4) && it.matches(Regex("[0-9A-F]{6}")) }?.let {
            val first = it.take(2).toInt(16)
            "${"PCBU"[first shr 6]}${(first shr 4) and 3}${it.substring(1, 4)}-${it.takeLast(2)}"
        }
        val display = if (uds) converted ?: "DTC ${raw ?: code.code}" else code.code
        val classic = !uds && code.code.matches(Regex("[PBCU][0-3][0-9A-Fa-f]{3}"))
        val catalog = if (classic || converted != null) FaultExplanationCatalog.lookup((converted ?: code.code).take(5), profile) else null
        val title = catalog?.description ?: if (uds) "Código sin descripción verificada para esta centralita"
            else code.description.takeIf { it.isNotBlank() } ?: "Código sin descripción verificada"
        val status = code.statusByte?.takeIf { it in 0..255 }
        val availability = code.statusAvailability?.takeIf { it in 0..255 }
        fun flag(bit: Int) = status != null && availability != null && availability and bit != 0 && status and bit != 0
        val state = if (uds) when {
            flag(0x01) -> FaultState.CURRENT
            flag(0x08) -> FaultState.CONFIRMED
            flag(0x04) -> FaultState.PENDING
            flag(0x80) -> FaultState.UNKNOWN
            flag(0x20) || flag(0x02) -> FaultState.HISTORY
            flag(0x40) || flag(0x10) -> FaultState.TEST_INCOMPLETE
            else -> FaultState.UNKNOWN
        } else when (kind) {
            FaultKind.STORED, FaultKind.PERMANENT -> FaultState.CONFIRMED
            FaultKind.PENDING -> FaultState.PENDING
            else -> FaultState.UNKNOWN
        }
        val label = when (state) {
            FaultState.CURRENT -> "Fallo actual"
            FaultState.CONFIRMED -> if (kind == FaultKind.PERMANENT) "Código permanente" else "Fallo confirmado"
            FaultState.PENDING -> "Pendiente de confirmar"
            FaultState.HISTORY -> "Fallo registrado anteriormente"
            FaultState.TEST_INCOMPLETE -> "Prueba incompleta"
            FaultState.UNKNOWN -> if (flag(0x80)) "Testigo solicitado" else "Estado no determinado"
        }
        val explanation = when (state) {
            FaultState.CURRENT -> "La centralita indica que la prueba está fallando en el momento de la lectura."
            FaultState.CONFIRMED -> if (kind == FaultKind.PERMANENT) "La ECU conserva este código hasta verificar las condiciones de recuperación; no acredita que falle ahora."
                else "La centralita ha confirmado el código; confirmado no significa necesariamente que esté fallando ahora."
            FaultState.PENDING -> "La centralita conserva un fallo pendiente de confirmación. Repite la lectura tras otro ciclo de uso."
            FaultState.HISTORY -> if (flag(0x20)) "La prueba falló al menos una vez desde el último borrado. Este estado no acredita un fallo actual."
                else "La prueba falló durante este ciclo de uso; este indicador no acredita que siga fallando ahora."
            FaultState.TEST_INCOMPLETE -> "La centralita todavía no ha completado esta prueba. Un código de prueba incompleta no equivale a una avería activa."
            FaultState.UNKNOWN -> if (flag(0x80)) "La centralita solicita un testigo. Este indicador por sí solo no acredita un fallo actual ni determina su gravedad mecánica."
                else "La respuesta no permite determinar un estado de avería fiable. Conserva el código para contrastarlo."
        }
        val priority = when (state) {
            FaultState.CURRENT -> "Revisar primero"
            FaultState.CONFIRMED, FaultState.PENDING -> "Comprobar y repetir lectura"
            FaultState.HISTORY -> "Contrastar con el historial"
            FaultState.TEST_INCOMPLETE -> "Repetir tras completar las pruebas"
            FaultState.UNKNOWN -> if (flag(0x80)) "Revisar la indicación del cuadro" else "Completar identificación y lectura"
        }
        val details = buildList {
            if (uds) {
                add("Código original: ${raw ?: code.code}")
                add("Estado: ${status?.let { "0x%02X".format(Locale.ROOT, it) } ?: "no disponible"}")
                add("Estados disponibles: ${availability?.let { "0x%02X".format(Locale.ROOT, it) } ?: "sin confirmar"}")
                add("Formato DTC: ${code.dtcFormat?.let { "0x%02X".format(Locale.ROOT, it) } ?: "sin identificar; no se convierte a P/B/C/U"}")
                if (flag(0x01)) add("Fallo actual indicado por la centralita")
                if (flag(0x02)) add("La prueba falló durante este ciclo de uso")
                if (flag(0x04)) add("Código pendiente de confirmación")
                if (flag(0x08)) add("Código confirmado por la centralita")
                if (flag(0x20)) add("Fallo observado desde el último borrado")
                if (flag(0x40)) add("Prueba incompleta durante este ciclo de uso")
                if (flag(0x10)) add("Prueba incompleta desde el último borrado")
                if (flag(0x80)) add("La centralita solicita un testigo; no determina su gravedad mecánica")
                if (status != null && availability != null && status and availability.inv() and 255 != 0)
                    add("La respuesta activa bits que no anuncia como disponibles; se conservan sin interpretarlos")
            }
            catalog?.let { add(it.context); add("Fuente: ${it.source}") }
        }
        return FaultInterpretation(code.ecu, display, title, state, label, explanation, priority,
            if (catalog == null) "Identifica la centralita y contrasta el código con su documentación antes de decidir una reparación."
            else "Contrasta síntomas e historial y comprueba el sistema indicado antes de decidir una reparación.", details)
    }
}
