package com.ingenierosweb.jumper.domain

/** PID meanings checked against python-OBD obd/decoders.py and obd/codes.py. */
object StandardSignalDisplay {
    fun label(key: String): String? = when (key) {
        "fuel_system_status" -> "Regulación de combustible"
        "oxygen_sensor_presence" -> "Sondas lambda indicadas"
        "obd_compliance" -> "Norma de diagnóstico OBD"
        "distance_with_mil" -> "Distancia con testigo MIL encendido"
        else -> null
    }

    fun value(reading: Reading): String? {
        if (reading.key !in setOf("fuel_system_status", "oxygen_sensor_presence", "obd_compliance")) return null
        val number = reading.value
        if (!number.isFinite() || number !in 0.0..255.0 || number != number.toInt().toDouble()) return null
        val code = number.toInt()
        return when (reading.key) {
            "fuel_system_status" -> when (code) {
                1 -> "Circuito abierto: temperatura de motor insuficiente"
                2 -> "Circuito cerrado: regulación con sonda lambda"
                4 -> "Circuito abierto: carga del motor o corte de combustible en retención"
                8 -> "Circuito abierto: fallo del sistema detectado"
                16 -> "Circuito cerrado: fallo en la realimentación de la sonda lambda"
                else -> "Estado de regulación no identificado (código $code)"
            }
            "oxygen_sensor_presence" -> (0..7).filter { code and (1 shl it) != 0 }
                .joinToString(" · ") { "B${it / 4 + 1}S${it % 4 + 1}" }.ifEmpty { "Sin sensores indicados" }
            else -> compliance[code] ?: "Norma no identificada (código $code)"
        }
    }

    private val compliance = mapOf(
        1 to "OBD-II (CARB)", 2 to "OBD (EPA)", 3 to "OBD y OBD-II", 4 to "OBD-I", 5 to "Sin conformidad OBD",
        6 to "EOBD (Europa)", 7 to "EOBD y OBD-II", 8 to "EOBD y OBD", 9 to "EOBD, OBD y OBD-II",
        10 to "JOBD (Japón)", 11 to "JOBD y OBD-II", 12 to "JOBD y EOBD", 13 to "JOBD, EOBD y OBD-II",
        17 to "Diagnóstico del fabricante de motor (EMD)", 18 to "Diagnóstico ampliado del fabricante de motor (EMD+)",
        19 to "Diagnóstico parcial de vehículos pesados (HD OBD-C)", 20 to "Diagnóstico de vehículos pesados (HD OBD)",
        21 to "Diagnóstico armonizado mundial (WWH OBD)",
        23 to "HD EOBD etapa I sin control de NOx", 24 to "HD EOBD etapa I con control de NOx",
        25 to "HD EOBD etapa II sin control de NOx", 26 to "HD EOBD etapa II con control de NOx",
        28 to "OBD de Brasil, fase 1 (OBDBr-1)", 29 to "OBD de Brasil, fase 2 (OBDBr-2)",
        30 to "OBD de Corea (KOBD)", 31 to "OBD de India I (IOBD I)", 32 to "OBD de India II (IOBD II)",
        33 to "HD EOBD etapa VI",
    )
}
