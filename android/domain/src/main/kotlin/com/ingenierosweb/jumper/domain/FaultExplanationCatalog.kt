package com.ingenierosweb.jumper.domain

enum class FaultExplanationScope { GENERAL, PROFILE_SPECIFIC }
data class FaultExplanation(val description: String, val scope: FaultExplanationScope, val source: String, val context: String)
object FaultExplanationCatalog {
    fun lookup(code: String, profile: VehicleProfile): FaultExplanation? {
        val normalized = code.trim().uppercase(java.util.Locale.ROOT)
        val general = when (normalized) {
            "P0606" -> "Supervisión del procesador del módulo de control"
            "P204B" -> "Comprobación de la señal del sensor de presión de AdBlue / reductante"
            "P20EA" -> "Alimentación del módulo de AdBlue / reductante: desconexión antes de completar la secuencia"
            else -> null
        }
        if (general != null) return FaultExplanation(general, FaultExplanationScope.GENERAL,
            when (normalized) {
                "P204B" -> "Ford · Diesel OBD Operation Summary · DOBDSM1202 · https://www.fordservicecontent.com/ford_content/catalog/motorcraft/DOBDSM1202.pdf"
                "P20EA" -> "Ford · Diesel OBD Operation Summary · DOBDSM1900 · https://www.fordservicecontent.com/Ford_Content/catalog/motorcraft/DOBDSM1900.pdf"
                else -> "Ford · OBD Operations Summary Gasoline 2020–2023 · https://www.fordservicecontent.com/Ford_Content/Catalog/OBDII/OBD-Operations-Summary-Gasoline-2020-2023-Update.pdf"
            }, "Referencia general del código base; no identifica la causa ni interpreta el subtipo específico de esta centralita. Requiere codificación SAE confirmada para códigos UDS.")
        return when (normalized) {
            "U0426" -> FaultExplanation("Datos no válidos recibidos del módulo inmovilizador",
                FaultExplanationScope.GENERAL, "Ford · 2012 OBD-II Codes · p. 44 · https://performanceparts.ford.com/Download/BOSS302SPDFs/2012_BOSS302S_OBDII_codes.pdf",
                "Definición general; no acredita la interpretación específica para la marca, modelo, año o ECU de este vehículo.")
            "U1700" -> FaultExplanation("Código de comunicación de red específico del fabricante",
                FaultExplanationScope.GENERAL, "Clasificación OBD de la familia U1xxx; definición específica pendiente",
                "Se necesita el catálogo de la centralita identificada para precisar qué comunicación describe.")
            else -> null
        }
    }
}
