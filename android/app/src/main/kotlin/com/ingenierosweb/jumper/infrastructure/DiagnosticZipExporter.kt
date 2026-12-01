package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.EngineProtocol
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class DiagnosticExportSource(val name: String, val file: File, val length: Long, val bytes: ByteArray? = null) {
    companion object {
        fun snapshot(name: String, file: File, bytes: ByteArray = file.readBytes()) =
            DiagnosticExportSource(name, file, bytes.size.toLong(), bytes)

        fun prefix(name: String, file: File) = DiagnosticExportSource(name, file, file.length())
    }
}

/** Writes a captured set of files without holding the recorder's lock. */
internal class DiagnosticZipExporter {
    fun export(output: OutputStream, snapshot: List<DiagnosticExportSource>, deviceJson: String, tankSettingsJson: String) {
        ZipOutputStream(output.buffered()).use { zip ->
            fun entry(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
            entry("device.json", deviceJson)
            entry("signal-dictionary.csv", EngineProtocol.dictionaryCsv())
            entry("tank-settings.json", tankSettingsJson)
            entry("tank-consumption-methods.txt", "Contador de tramo: diferencia de litros ECU desde su base, multiplicados por el factor congelado del viaje si existe. No suma la estimación por inyección. Media=litros/distancia GPS*100, mínimo0,1km y cobertura80%. Reiniciar tramo guarda evento y cambia base; conserva muestras. fuel_level es porcentaje bruto de la ECU; aforador desactivado por defecto. Capacidad configurada por el usuario. Variación de depósito orientativa=capacidad*(porcentaje_inicial_estable-porcentaje_final_estable)/100. Mediana de al menos3 lecturas durante20s en parado<=1km/h y dispersión<=1 punto. Caída mínima2 puntos y distancia mínima1km para media. Subida>=2 puntos bloquea hasta reinicio. No equivale a consumo instantáneo ni a un caudalímetro. Al recuperar se inicia nueva base estable, conservando última medición en eventos.\n")
            entry("consumption-methods.txt", "Consumo ECU original en estimated_liters y telemetry key=fuel. applied_fuel_factor identifica el factor congelado al iniciar el viaje; null/ausente=sin calibración. Litros ajustados=estimated_liters*factor. refuels.json contiene litros/odómetro introducidos y observaciones acumuladas al repostar; no es una lectura del aforador. Primer lleno=base; siguiente lleno suma parciales+cierre. Calibración exige cobertura y distancia suficientes. fuel_injection es experimental: volumen total mm3/i * RPM * número confirmado de cilindros * 30 / 1000000=l/h; es una segunda derivación de datos ECU, no un caudalímetro independiente. Sin RPM reciente no se calcula. injection_liters tiene su propia cobertura y no rellena huecos.\n")
            entry("journey-and-refuel-methods.txt", "timing separa moving_seconds, idle_seconds, stopped_seconds y unknown_seconds; su suma es el tiempo global desde el inicio. Evidencias caducan a los10s; no se rellena movimiento en huecos ni recuperación. Inicio automático: RPM>400 y movimiento>=3km/h confirmado3s. Paradas breves mantienen viaje;30min de parada observada continua cierran el viaje automático. El odómetro ECU puede diferir del cuadro. refuels.schema_version2 añade price_per_liter_eur y procedencia/fecha del odómetro; v1 sigue legible. Importe=litros*EUR/l; sin precio no se inventa gasto. EUR/100km usa el último periodo lleno-a-lleno con precios completos. Repostaje en viaje exige velocidad ECU reciente<3km/h sin GPS que la contradiga; observación del viaje activo tiene hasta5s de retraso y se cuenta una sola vez. Tramas descartadas por correlación permanecen en RX_IGNORED/RX_STALE_HEX.\n")
            entry("parked-fuel-methods.txt", "Calefacción estacionaria desde depósito principal: los llenados incluyen consumo auxiliar no observado por la ECU; se pausa calibración del motor. Los factores congelados de viajes anteriores se conservan. parked-fuel.json guarda referencia estable con UTC/odómetro/capacidad; parked-fuel-history.jsonl guarda bajadas en parado. Comparación orientativa entre puntos de igual capacidad y odómetro (tolerancia0,1km), caída mínima2puntos. No atribuye causa calefacción ni rellena huecos. Exige aforador marcado fiable, capacidad real, tres muestras estables20s y velocidad ECU reciente<=1km/h. La inclinación y temperatura pueden alterar el nivel. No se mide mientras no hay conexión: se compara al reconectar. Aforador desactivado/averiado=no se inventan litros.\n")
            entry("heater-log-methods.txt", "heater-log.json: diario independiente de calefacción. Días anotados no equivalen a24h encendida; horas opcionales. UNKNOWN=litros/coste pendientes. MEASURED=litros indicados por el usuario solo de calefacción. Referencia propia=sumalitros/sumahoras únicamente de entradasMEASURED con horas; sin modelo ni referencia no se supone l/h. ESTIMATED=horas*referencia fijada al guardar, no entrena nuevas referencias. STATIONARY_DROP=bajada orientativa de aforador fiable asignada por usuario tras confirmar motor apagado e intervalo; cada comparación solo puedeasignarseuna vez. Su incertidumbre se conserva y no entrena l/h. EUR=litros*precio guardado en esa entrada, sin reescribirhistóricos. Desglose del gasoil comprado: nunca se suma de nuevo a repostajes. La calibración del motor por llenados sigue en pausa.\n")
            entry("LEEME.txt", "CarDayLog: datos originales y derivados. Contiene ubicaciones y repostajes introducidos por el usuario. Las sesiones sintéticas de versiones antiguas se excluyen de esta exportación. complete=false indica sesión activa o interrumpida. No se eliminan viajes por cantidad. Tramas segmentadas cada20MiB; si falta espacio se pausa la traza y queda registrado. GPX usa MSL cuando existe o WGS84, referencia en extensión por punto. La altitud sin precisión no acredita desnivel. Incluye sensores disponibles, no identifica averías. Sin claves ni contraseñas.\n")
            for (source in snapshot) {
                zip.putNextEntry(ZipEntry(source.name))
                if (source.bytes != null) zip.write(source.bytes)
                else LimitedInput(source.file.inputStream(), source.length).use { it.copyTo(zip) }
                zip.closeEntry()
            }
            val gps = snapshot.filter { it.file.name.startsWith("gps") && it.file.extension == "csv" }.groupBy { requireNotNull(it.file.parentFile) }
            for ((_, sources) in gps) {
                val prefix = sources.first().name.substringBeforeLast("/", "")
                val name = if (prefix.isEmpty()) "route.gpx" else "$prefix/route.gpx"
                zip.putNextEntry(ZipEntry(name))
                fun write(text: String) { zip.write(text.toByteArray()) }
                write("<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx version=\"1.1\" creator=\"CarDayLog\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:jumper=\"urn:jumper:telemetry\"><trk><name>CarDayLog</name>")
                // Legacy GPS precedes the extended file created when that trip resumes.
                for (source in sources.sortedWith(compareBy<DiagnosticExportSource> { it.file.name != "gps.csv" }.thenBy { it.file.name })) {
                    write("<trkseg>")
                    var previousReference: String? = null
                    csvRows(source.file, source.length) { row ->
                        val lat = row.number("latitude"); val lon = row.number("longitude")
                        if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                            val msl = row.number("altitude_msl_m")
                            val altitude = msl ?: row.number("altitude_wgs84_m")
                            val reference = if (msl != null) "MSL" else "WGS84"
                            if (altitude != null) {
                                if (previousReference != null && previousReference != reference) write("</trkseg><trkseg>")
                                previousReference = reference
                            }
                            write("<trkpt lat=\"$lat\" lon=\"$lon\">")
                            if (altitude != null) write("<ele>$altitude</ele>")
                            val time = row["fix_utc"].orEmpty().ifBlank { row["utc"].orEmpty() }
                            if (runCatching { Instant.parse(time) }.isSuccess) write("<time>$time</time>")
                            write("<extensions><jumper:altitudeReference>${if (msl != null) "MSL" else "WGS84"}</jumper:altitudeReference>")
                            row.number("accuracy_m")?.let { write("<jumper:accuracyM>$it</jumper:accuracyM>") }
                            row.number(if (msl != null) "msl_accuracy_m" else "vertical_accuracy_m")?.let { write("<jumper:verticalAccuracyM>$it</jumper:verticalAccuracyM>") }
                            write("</extensions></trkpt>")
                        }
                    }
                    write("</trkseg>")
                }
                write("</trk></gpx>")
                zip.closeEntry()
            }
        }
    }
}
