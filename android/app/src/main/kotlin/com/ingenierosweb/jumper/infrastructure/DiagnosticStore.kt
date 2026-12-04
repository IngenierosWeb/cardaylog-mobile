package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.os.Build
import com.ingenierosweb.jumper.BuildConfig
import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.domain.*
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.util.UUID

class DiagnosticStore(
    private val context: Context,
    private val tankSettings: TankSettingsRepository = TankSettingsPersistence(context),
) : FuelObservationSource, TripCheckpointRepository {
    private val root = File(context.filesDir, "diagnostics").canonicalFile.apply { mkdirs() }
    private val sessions = File(root, "sessions").apply { mkdirs() }
    private var vehicleDescriptor: Vehicle? = null
    private var active: File? = null
    private var gpsFile: File? = null
    private var sampleCount = 0L
    private var traceIndex = 0
    private var lowSpaceReported = false
    private var rawTruncated = false

    data class Recovery(val id: String, val demo: Boolean, val automatic: Boolean, val startedMs: Long,
        val distance: Double, val liters: Double, val covered: Double, val duration: Long, val samples: Long,
        val terrain: TerrainSnapshot = TerrainSnapshot(), val appliedFuelFactor: Double? = null,
        val injectionLiters: Double = 0.0, val injectionCoveredSeconds: Double = 0.0,
        val consumptionBaseline: ConsumptionCounters = ConsumptionCounters(),
        val timing: TripTimingSnapshot = TripTimingSnapshot(), val lastVehicleReadingMs: Long? = null,
        val ecuDistance: DistanceSnapshot = DistanceSnapshot(), val disconnection: TripDisconnection? = null)

    @Synchronized override fun checkpoint(checkpoint: RecordingCheckpoint) {
        val dir = active ?: return
        val file = File(dir, "session.json")
        val meta = readJson(file).put("distance_km", checkpoint.distanceKm).put("estimated_liters", observedFuelLiters(checkpoint.liters, checkpoint.fuelCoveredSeconds))
            .put("writer_version", BuildConfig.VERSION_NAME).put("writer_version_code", BuildConfig.VERSION_CODE)
            .put("duration_seconds", checkpoint.durationSeconds).put("fuel_covered_seconds", checkpoint.fuelCoveredSeconds)
            .put("terrain", TripJson.terrain(checkpoint.terrain)).put("samples", sampleCount)
            .put("ecu_distance", TripJson.distance(checkpoint.ecuDistance))
            .put("applied_fuel_factor", checkpoint.appliedFuelFactor)
            .put("calibration_periods", checkpoint.calibrationPeriods)
            .put("injection_liters", observedFuelLiters(checkpoint.injectionLiters, checkpoint.injectionCoveredSeconds))
            .put("injection_covered_seconds", checkpoint.injectionCoveredSeconds)
            .put("recovery_fuel_counters", JSONObject().put("ecu_liters", checkpoint.liters).put("injection_liters", checkpoint.injectionLiters))
            .put("consumption_segment_baseline", TripConsumptionJson.counters(checkpoint.consumptionBaseline))
            .put("consumption_segment", TripConsumptionJson.segment(checkpoint.consumptionSegment))
            .put("tank_settings", TripConsumptionJson.settings(checkpoint.tankSettings)).put("tank_level", TripConsumptionJson.tank(checkpoint.tankLevel))
            .put("timing", TripTimingJson.encode(checkpoint.timing))
            .put("automatic", checkpoint.automatic).put("last_vehicle_reading_ms", checkpoint.lastVehicleReadingMs)
            .put("disconnection", checkpoint.disconnection?.let {
                JSONObject().put("elapsed_ms", it.elapsedMs).put("wall_time_ms", it.wallTimeMs)
            })
            .put("checkpoint_utc", Instant.now().toString())
        val level = checkpoint.tankLevel
        if (level.usedLiters != null) meta.put("last_measured_tank_level", TripConsumptionJson.tank(level))
        writeJson(file, meta)
        writeJson(File(root, "running.json"), JSONObject().put("id", dir.name).put("started_ms", checkpoint.startedMs)
            .put("automatic", checkpoint.automatic).put("boot", android.provider.Settings.Global.getInt(context.contentResolver, "boot_count", -1)))
    }
    @Synchronized fun recover(allowReal: Boolean = true, nowMs: Long = android.os.SystemClock.elapsedRealtime()): Recovery? {
        closeExpiredDisconnected(nowMs)
        val pointer = File(root, "running.json")
        if (!pointer.exists() && !File(root, "running.json.bak").exists()) return null
        return runCatching {
            val p = readJson(pointer)
            if (p.optInt("boot", -2) != android.provider.Settings.Global.getInt(context.contentResolver, "boot_count", -1)) {
                android.util.AtomicFile(pointer).delete(); return null
            }
            val dir = sessionDirectory(p.getString("id"))
            val meta = readJson(File(dir, "session.json"))
            check(!meta.optBoolean("complete"))
            if (meta.optBoolean("demo") || !allowReal) return null
            if (meta.optBoolean("interrupted")) { android.util.AtomicFile(pointer).delete(); return null }
            if (!TripRecoveryPolicy.canResume(p.getLong("started_ms"), meta.optLong("duration_seconds"), nowMs)) {
                meta.put("interrupted", true).put("complete", false).put("end_reason", "recovery_gap")
                    .put("archived_utc", Instant.now().toString())
                writeJson(File(dir, "session.json"), meta)
                android.util.AtomicFile(pointer).delete()
                event("recovery_gap_archived", "${dir.name}: registro interrumpido; se conservan el último checkpoint y sus tiempos")
                return null
            }
            // Keep the last physical comparison while recovery starts a new operational window.
            meta.optJSONObject("tank_level")?.takeIf { it.has("used_liters") }?.let {
                meta.put("last_measured_tank_level", it)
                writeJson(File(dir, "session.json"), meta)
            }
            active = dir; sampleCount = meta.optLong("samples")
            rawTruncated = meta.optBoolean("trace_truncated")
            traceIndex = dir.listFiles().orEmpty().count { it.name.startsWith("obd-trace") && it.extension == "jsonl" }.coerceAtLeast(1) - 1
            gpsFile = File(dir, "gps.csv").let { original ->
                if (original.exists() && original.bufferedReader().use { it.readLine().orEmpty() }.contains("altitude_wgs84_m")) original
                else File(dir, "gps-extended.csv").apply { if (!exists()) writeText(GPS_HEADER) }
            }
            event("session_recovered", dir.name)
            meta.optJSONObject("tank_level")?.let { event("tank_measurement_before_recovery", it.toString()) }
            val distance = meta.optDouble("distance_km", 0.0)
            val counters = meta.optJSONObject("recovery_fuel_counters")
            Recovery(dir.name, meta.optBoolean("demo"), p.optBoolean("automatic"), p.getLong("started_ms"),
                distance, counters?.optDouble("ecu_liters") ?: meta.optDouble("estimated_liters", 0.0), meta.optDouble("fuel_covered_seconds", 0.0),
                meta.optLong("duration_seconds"), sampleCount, TripJson.terrain(meta.optJSONObject("terrain"), distance),
                if (meta.has("applied_fuel_factor")) meta.optDouble("applied_fuel_factor").takeIf { it.isFinite() && it in 0.5..2.0 } else null,
                counters?.optDouble("injection_liters") ?: meta.optDouble("injection_liters", 0.0), meta.optDouble("injection_covered_seconds", 0.0),
                TripConsumptionJson.counters(meta.optJSONObject("consumption_segment_baseline")),
                TripTimingJson.decode(meta.optJSONObject("timing")) ?: TripTimingSnapshot(unknownSeconds = meta.optLong("duration_seconds").toDouble()),
                (meta.opt("last_vehicle_reading_ms") as? Number)?.toLong()?.takeIf { it >= 0 && it <= nowMs },
                TripJson.distance(meta.optJSONObject("ecu_distance")), disconnection(meta))
        }.getOrElse { event("recovery_failed", "Se conservan los archivos del registro interrumpido", it); null }
    }
    private fun disconnection(meta: JSONObject): TripDisconnection? = meta.optJSONObject("disconnection")?.let {
        TripDisconnection(it.getLong("elapsed_ms"), it.getLong("wall_time_ms"))
    }

    /** Finalize a persisted frozen trip even when GPS, Bluetooth or identity are unavailable after restart. */
    @Synchronized fun closeExpiredDisconnected(nowMs: Long = android.os.SystemClock.elapsedRealtime()): Boolean {
        if (active != null) return false
        return runCatching {
            val pointer = File(root, "running.json")
            if (!pointer.exists() && !File(root, "running.json.bak").exists()) return false
            val p = readJson(pointer)
            val dir = sessionDirectory(p.getString("id"))
            val file = File(dir, "session.json")
            val meta = readJson(file)
            val loss = disconnection(meta) ?: return false
            val sameBoot = p.optInt("boot", -2) == android.provider.Settings.Global.getInt(context.contentResolver, "boot_count", -1)
            if (loss.canResume(nowMs, sameBoot)) return false
            writeJson(file, meta.apply { remove("recovery_fuel_counters") }
                .put("ended", Instant.ofEpochMilli(loss.wallTimeMs).toString()).put("finalized_utc", Instant.now().toString())
                .put("complete", true).put("interrupted", false).put("end_reason", "vehicle_disconnected_timeout"))
            android.util.AtomicFile(pointer).delete()
            event("disconnected_trip_finalized", "${dir.name}: final conservado en la pérdida de enlace")
            true
        }.getOrElse {
            event("disconnected_trip_finalize_failed", "Se conserva el registro para reintentar su cierre", it)
            false
        }
    }
    @Synchronized fun event(kind: String, message: String, error: Throwable? = null) {
        val json = JSONObject().put("utc", Instant.now().toString()).put("kind", kind).put("message", DiagnosticRedaction.text(message))
        error?.let { json.put("stack", DiagnosticRedaction.text(it.stackTraceToString())) }
        val line = json.toString() + "\n"
        val log = File(root, "app-events.jsonl")
        if (log.length() > 2 * 1024 * 1024) {
            val previous = File(root, "app-events-previous.jsonl")
            archiveSegment(previous); archiveSegment(log)
        }
        log.appendText(line)
        active?.let { File(it, "events.jsonl").appendText(line) }
        DiagnosticChanges.changed()
    }
    @Synchronized fun recordCrash(thread: String, error: Throwable) {
        event("crash", thread, error)
        val detail = Instant.now().toString() + "\n" + DiagnosticRedaction.text(error.stackTraceToString())
        File(root, "crashes/${UUID.randomUUID()}.txt").apply { parentFile!!.mkdirs(); writeText(detail) }
        File(root, "last-crash.txt").writeText(detail)
        DiagnosticChanges.changed()
    }
    @Synchronized fun start(): String {
        check(active == null)
        check(hasSpace()) { "Queda poco espacio en el móvil. Exporta o libera espacio antes de iniciar otro viaje." }
        val id = Instant.now().toString().replace(":", "-") + "-" + UUID.randomUUID().toString().take(6)
        active = File(sessions, id).apply { mkdirs() }
        sampleCount = 0; traceIndex = 0; rawTruncated = false; lowSpaceReported = false
        writeJson(File(active, "session.json"), metadata().put("id", id).put("started", Instant.now().toString()).put("demo", false).put("complete", false))
        File(active, "telemetry.csv").writeText("utc,elapsed_ms,source,key,value,unit\n")
        gpsFile = File(active, "gps.csv").apply { writeText(GPS_HEADER) }
        File(active, "signal-dictionary.csv").writeText(EngineProtocol.dictionaryCsv())
        event("session_start", id)
        return id
    }
    @Synchronized fun reading(r: Reading, source: String = "ecu") {
        val now = Instant.now()
        val row = CsvCodec.row(listOf(now, r.elapsedMs, source, r.key, r.value, r.unit))
        if (hasSpace()) {
            val live = File(root, "live").apply { mkdirs() }
            val file = File(live, "obd-${now.toString().take(10)}.csv")
            if (!file.exists()) file.writeText("utc,elapsed_ms,source,key,value,unit\n")
            file.appendText(row)
            DiagnosticChanges.changed()
        }
        val dir = active ?: return
        File(dir, "telemetry.csv").appendText(row)
        sampleCount++
        DiagnosticChanges.changed()
    }
    @Synchronized fun gps(elapsedMs: Long, lat: Double, lon: Double, accuracy: Float, speed: Double?, speedAccuracy: Float?) =
        gps(GpsRecord(elapsedMs, lat, lon, accuracy.toDouble(), speed, speedAccuracy?.toDouble()))

    @Synchronized fun gps(record: GpsRecord) {
        val file = gpsFile ?: return
        file.appendText(CsvCodec.row(listOf(Instant.now(), record.elapsedMs, record.latitude, record.longitude,
            record.accuracyM, record.speedKmh, record.speedAccuracyMs,
            record.fixTimeMs?.let { Instant.ofEpochMilli(it) }, record.altitudeWgs84M, record.verticalAccuracyM,
            record.altitudeMslM, record.mslAccuracyM, record.bearingDegrees, record.bearingAccuracyDegrees,
            record.provider, record.isMock, record.elapsedUncertaintyNs, record.extras)))
        sampleCount++
        DiagnosticChanges.changed()
    }
    @Synchronized fun sensor(kind: String, elapsedMs: Long, values: JSONObject) {
        val dir = active ?: return
        if (!hasSpace()) return
        File(dir, "phone-sensors.jsonl").appendText(JSONObject().put("utc", Instant.now().toString()).put("elapsed_ms", elapsedMs)
            .put("kind", kind).put("data", DiagnosticRedaction.json(values)).toString() + "\n")
        DiagnosticChanges.changed()
    }
    @Synchronized fun trace(direction: String, data: String) {
        if (!hasSpace()) {
            rawTruncated = true
            if (!lowSpaceReported) { lowSpaceReported = true; event("storage_low", "Espacio bajo: se conserva telemetría, se pausa la traza detallada") }
            return
        }
        val dir = active ?: root
        var target = File(dir, if (active != null) traceName() else "connection-trace.jsonl")
        if (active == null && target.length() > 2 * 1024 * 1024) {
            val previous = File(root, "connection-trace-previous.jsonl")
            archiveSegment(previous); archiveSegment(target)
        } else if (active != null && target.length() > 20 * 1024 * 1024) {
            traceIndex++; target = File(dir, traceName())
        }
        target.appendText(JSONObject().put("utc", Instant.now().toString()).put("direction", direction).put("data", DiagnosticRedaction.text(data)).toString() + "\n")
        DiagnosticChanges.changed()
    }
    private fun archiveSegment(file: File) {
        if (!file.exists()) return
        val destination = File(root, "segments/${file.nameWithoutExtension}-${UUID.randomUUID()}.${file.extension}")
        destination.parentFile!!.mkdirs()
        check(file.renameTo(destination)) { "No se pudo conservar la traza anterior" }
    }
    private fun traceName() = if (traceIndex == 0) "obd-trace.jsonl" else "obd-trace-%03d.jsonl".format(traceIndex)

    @Synchronized fun stop(distance: Double, liters: Double, duration: Long, coverage: Double, interrupted: Boolean = false, reason: String? = null,
                           endedWallTimeMs: Long? = null) {
        active?.let {
            val file = File(it, "session.json")
            writeJson(file, readJson(file).apply { remove("recovery_fuel_counters") }
                .put("ended", endedWallTimeMs?.let { time -> Instant.ofEpochMilli(time) }?.toString() ?: Instant.now().toString())
                .put("finalized_utc", Instant.now().toString()).put("complete", !interrupted)
                .put("interrupted", interrupted).put("end_reason", reason ?: "finished")
                .put("distance_km", distance).put("estimated_liters", observedFuelLiters(liters, coverage)).put("duration_seconds", duration)
                .put("fuel_covered_seconds", coverage).put("samples", sampleCount).put("trace_truncated", rawTruncated))
        }
        event("session_stop", if (interrupted) "Registro archivado como interrumpido: $reason" else "Registro finalizado")
        active = null; gpsFile = null
        android.util.AtomicFile(File(root, "running.json")).delete()
    }
    @Synchronized fun history(): List<TripSummary> = sessions.listFiles().orEmpty().filter { it.isDirectory }.sortedByDescending { it.name }.mapNotNull { dir ->
        runCatching {
            val meta = readJson(File(dir, "session.json"))
            if (meta.optBoolean("demo")) return@mapNotNull null
            TripSummary(dir.name, meta.optString("started"), false, meta.optLong("samples"),
                dir.walkTopDown().filter { it.isFile }.sumOf { it.length() },
                durationSeconds = meta.nonNegativeLong("duration_seconds"),
                distanceKm = meta.nonNegativeDouble("distance_km"),
                liters = observedFuelLiters(meta.nonNegativeDouble("estimated_liters"), meta.nonNegativeDouble("fuel_covered_seconds")),
                complete = meta.opt("complete") as? Boolean, interrupted = meta.optBoolean("interrupted"))
        }.getOrNull()
    }
    private fun JSONObject.nonNegativeDouble(key: String): Double? =
        (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }

    private fun JSONObject.nonNegativeLong(key: String): Long? = when (val value = opt(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }?.takeIf { it >= 0 }

    fun routes(vehicleId: String): RouteHistory {
        val descriptor = synchronized(this) { vehicleDescriptor }
        require(descriptor == null || descriptor.id == vehicleId) { "El vehículo ha cambiado" }
        val directories = sessions.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }
        val routes = directories.mapNotNull { directory ->
            if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
            val meta = runCatching { synchronized(this) { readJson(File(directory, "session.json")) } }.getOrNull() ?: return@mapNotNull null
            if (meta.optBoolean("demo")) return@mapNotNull null
            val vehicle = meta.optJSONObject("vehicle")
            val recordedId = vehicle?.optString("id").orEmpty()
            val recordedVin = vehicle?.optString("vin").orEmpty().takeUnless { it == "null" }
            if (recordedId.isNotBlank() && recordedId != vehicleId) return@mapNotNull null
            if (!recordedVin.isNullOrBlank() && descriptor?.vin != recordedVin) return@mapNotNull null
            val segments = GpsRouteReader().read(directory)
            if (segments.isEmpty()) null else RecordedRoute(directory.name, segments)
        }
        return RouteHistory(vehicleId, routes)
    }

    fun details(id: String): TripDetails {
        val snapshot = synchronized(this) {
            val dir = sessionDirectory(id)
            val meta = readJson(File(dir, "session.json"))
            require(!meta.optBoolean("demo")) { "Este registro no corresponde a un viaje real" }
            Triple(dir, meta, dir.listFiles().orEmpty().filter { it.isFile }.associate { it.name to it.length() })
        }
        return TripFileReader().read(snapshot.first, snapshot.second, snapshot.third)
    }
    @Synchronized override fun fuelObservation(includeActive: Boolean): FuelObservation {
        var distance = 0.0; var liters = 0.0; var covered = 0.0; var duration = 0.0
        sessions.listFiles().orEmpty().filter { it.isDirectory }.forEach { directory ->
            val meta = readJson(File(directory, "session.json"))
            if ((meta.optBoolean("complete") || (includeActive && directory == active)) && !meta.optBoolean("demo")) {
                val km = meta.optDouble("distance_km", 0.0)
                val fuel = meta.optDouble("estimated_liters", 0.0)
                val seconds = meta.optDouble("duration_seconds", 0.0)
                val observed = meta.optDouble("fuel_covered_seconds", 0.0)
                check(listOf(km, fuel, seconds, observed).all { it.isFinite() && it >= 0 }) { "Datos de viaje no válidos para calibrar" }
                distance += km
                duration += seconds
                observedFuelLiters(meta.nonNegativeDouble("estimated_liters"), observed)?.let { measured ->
                    liters += measured
                    covered += minOf(observed, seconds)
                }
            }
        }
        return FuelObservation(distance, liters, covered, duration)
    }
    /** Caller holds this store's monitor while capturing files and their corresponding metadata. */
    private fun exportSnapshot(sessionId: String?, replacedFile: File? = null): List<DiagnosticExportSource> {
        val selected = sessionId?.let { sessionDirectory(it) }
        selected?.let { require(!readJson(File(it, "session.json")).optBoolean("demo")) { "Este registro no corresponde a un viaje real" } }
        // Preserve old files on disk, but never export synthetic sessions as vehicle data.
        val excluded = sessions.listFiles().orEmpty().filter { dir ->
            dir.isDirectory && runCatching { readJson(File(dir, "session.json")).optBoolean("demo") }.getOrDefault(false)
        }.toSet() + File(root, "documents")
        val files = if (selected == null) root.walkTopDown().onEnter { it !in excluded && !java.nio.file.Files.isSymbolicLink(it.toPath()) }.filter { it.isFile }.toList()
            else selected.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }.filter { it.isFile }.toList() + root.listFiles().orEmpty().filter { it.isFile && it.name != "running.json" }
        return files.filter { it != replacedFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) && !it.name.endsWith(".new") && !it.name.endsWith(".bak") }
            .map { file ->
                val name = file.relativeTo(root).invariantSeparatorsPath
                // Bluetooth history blocks are atomically published once and never rewritten.
                val immutableBlock = IMMUTABLE_VICTRON_BLOCK.matches(name)
                if (!immutableBlock && (file.parentFile == root || file.extension == "json"))
                    DiagnosticExportSource.snapshot(name, file)
                else DiagnosticExportSource.prefix(name, file)
            }
    }
    fun prepareExport(sessionId: String? = null, pendingIdentification: DiagnosticStore? = null,
                      runtimeContext: JSONObject? = null): DiagnosticExportPlan {
        require(pendingIdentification !== this)
        // Capture each namespace independently, without holding two store monitors at once.
        val pending = if (sessionId == null) pendingIdentification?.capturePendingSources().orEmpty() else emptyList()
        return synchronized(this) {
            val runtimeFile = runtimeContext?.let { File(root, RUNTIME_CONTEXT_FILE) }
            val sources = exportSnapshot(sessionId, runtimeFile).toMutableList()
            if (runtimeContext != null) sources += jsonSource(RUNTIME_CONTEXT_FILE, runtimeContext)
            sources += pending
            val settings = tankSettings.load()
            DiagnosticExportPlan(sources, metadata(settings).toString(2), TripConsumptionJson.settings(settings).toString(2))
        }
    }
    @Synchronized private fun capturePendingSources(): List<DiagnosticExportSource> {
        val files = exportSnapshot(null, File(root, "device.json")) +
            jsonSource("device.json", metadata().put("identity_confirmed", false))
        return files.map { it.copy(name = "pending-identification/${it.name}") }
    }
    private fun jsonSource(name: String, value: JSONObject): DiagnosticExportSource {
        val bytes = value.toString(2).toByteArray(Charsets.UTF_8)
        return DiagnosticExportSource.snapshot(name, File(root, name), bytes)
    }
    fun export(output: OutputStream, sessionId: String? = null, pendingIdentification: DiagnosticStore? = null) =
        prepareExport(sessionId, pendingIdentification).writeTo(output)
    private fun sessionDirectory(id: String): File {
        val directory = File(sessions, id).canonicalFile
        require(directory.parentFile == sessions.canonicalFile && directory.isDirectory) { "Viaje no válido" }
        return directory
    }
    private fun hasSpace() = root.usableSpace > 128L * 1024 * 1024
    fun storageAvailable() = root.usableSpace > 32L * 1024 * 1024
    private fun readJson(file: File): JSONObject = android.util.AtomicFile(file).openRead().bufferedReader().use { JSONObject(it.readText()) }
    private fun writeJson(file: File, json: JSONObject) {
        if (file.parentFile == root && file.name != "running.json") {
            DiagnosticJournal.snapshot(file, json)
            return
        }
        val safe = DiagnosticRedaction.json(json)
        val atomic = android.util.AtomicFile(file)
        val output = atomic.startWrite()
        try { output.write(safe.toString(2).toByteArray()); atomic.finishWrite(output); DiagnosticChanges.changed() }
        catch (error: Throwable) { atomic.failWrite(output); throw error }
    }
    private fun metadata(settings: TankSettings = tankSettings.load()) = JSONObject().put("schema_version", 2)
        .put("app_id", BuildConfig.APPLICATION_ID).put("version", BuildConfig.VERSION_NAME).put("version_code", BuildConfig.VERSION_CODE)
        .put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL).put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT)
        .put("generated", Instant.now().toString()).put("vehicle", vehicleDescriptor?.let(VehicleRegistry::encode))
        .put("profile", vehicleDescriptor?.profile?.name ?: "unassigned").put("auxiliary_fuel_consumer", vehicleDescriptor?.auxiliaryFuelConsumerPresent ?: false)
        .put("tank_settings", TripConsumptionJson.settings(settings))
        .put("capture", "GPS original1Hz; GNSS5s; presión/aceleración/giro1Hz si disponibles; batería60s; señales ECU por turnos")
    @Synchronized fun setVehicleDescriptor(vehicle: Vehicle) { vehicleDescriptor = vehicle; saveArchiveMetadata() }
    @Synchronized fun saveArchiveMetadata() {
        val file = File(root, "archive-metadata.json")
        val value = JSONObject().put("schema_version", 1).put("vehicle", vehicleDescriptor?.let(VehicleRegistry::encode))
            .put("tank_settings", TripConsumptionJson.settings(tankSettings.load()))
        if (!file.exists() || readJson(file).toString() != value.toString()) writeJson(file, value)
    }
    @Synchronized fun saveRuntimeContext(value: JSONObject) = writeJson(File(root, RUNTIME_CONTEXT_FILE), value)
    @Synchronized fun saveEcuIdentification(report: EcuIdentificationReport) {
        val vin = requireNotNull(vehicleDescriptor?.vin) { "Falta VIN para guardar la identificación" }
        val json = EcuIdentificationJson.encode(report, vin)
        val history = File(root, "ecu-identification").apply { mkdirs() }
        writeJson(File(history, "${UUID.randomUUID()}.json"), json)
        writeJson(File(root, "ecu-identification-latest.json"), json)
    }
    @Synchronized fun loadEcuIdentification(): EcuIdentificationReport? {
        val vin = vehicleDescriptor?.vin ?: return null
        val file = File(root, "ecu-identification-latest.json")
        if (!file.exists() && !File(file.path + ".bak").exists()) return null
        return runCatching { EcuIdentificationJson.decode(readJson(file), vin) }
            .getOrElse { event("ecu_identification_read_failed", "Se conserva el archivo original", it); null }
    }
    @Synchronized fun saveFaultReport(report: FaultReport) {
        val categories = org.json.JSONArray(report.categories.map { category ->
            JSONObject().put("kind", category.kind.name).put("status", category.status.name).put("message", category.message)
                .put("ecu", category.ecu).put("source_command", category.sourceCommand)
                .put("status_availability", category.statusAvailability).put("negative_response_code", category.negativeResponseCode)
                .put("codes", org.json.JSONArray(category.codes.map { code -> JSONObject().put("code", code.code).put("ecu", code.ecu).put("description", code.description)
                    .put("raw_dtc", code.rawDtc).put("status_byte", code.statusByte)
                    .put("status_availability", code.statusAvailability).put("source_command", code.sourceCommand).put("dtc_format", code.dtcFormat) }))
        })
        val json = JSONObject().put("utc", report.utc).put("mil_on", report.milOn)
            .put("reported_count", report.reportedCount).put("categories", categories).put("vehicle", vehicleDescriptor?.let(VehicleRegistry::encode))
        val history = File(root, "faults").apply { mkdirs() }
        writeJson(File(history, "${UUID.randomUUID()}.json"), json)
        writeJson(File(root, "faults-latest.json"), json)
    }
    @Synchronized fun loadFaultReport(): FaultReport? {
        val file = File(root, "faults-latest.json")
        if (!file.exists() && !File(file.path + ".bak").exists()) return null
        return runCatching {
            val json = readJson(file)
            val rows = json.getJSONArray("categories")
            FaultReport(json.getString("utc"), if (json.has("mil_on")) json.getBoolean("mil_on") else null,
                if (json.has("reported_count")) json.getInt("reported_count") else null,
                (0 until rows.length()).map { index ->
                    val row = rows.getJSONObject(index); val codes = row.getJSONArray("codes")
                    FaultCategory(FaultKind.valueOf(row.getString("kind")), FaultStatus.valueOf(row.getString("status")),
                        (0 until codes.length()).map { i -> val code = codes.getJSONObject(i); FaultCode(code.getString("code"), code.getString("ecu"), code.getString("description"),
                            code.optionalString("raw_dtc"), code.optionalInt("status_byte"), code.optionalInt("status_availability"), code.optionalString("source_command"), code.optionalInt("dtc_format")) },
                        row.optString("message"), row.optionalString("ecu"), row.optionalString("source_command"),
                        row.optionalInt("status_availability"), row.optionalInt("negative_response_code"))
                })
        }.getOrElse { event("fault_report_read_failed", "Se conserva el informe original", it); null }
    }
    @Synchronized fun saveModuleHistoryReport(report: ModuleHistoryReport) {
        val vin = requireNotNull(vehicleDescriptor?.vin)
        val json = ModuleHistoryReportJson.encode(report, vin)
        val history = File(root, "module-reports").apply { mkdirs() }
        writeJson(File(history, "${UUID.randomUUID()}.json"), json)
        writeJson(File(root, "module-report-latest.json"), json)
    }
    @Synchronized fun loadModuleHistoryReport(): ModuleHistoryReport? {
        val vin = vehicleDescriptor?.vin ?: return null
        for (name in listOf("module-report-latest.json", "ford-modules-latest.json")) {
            val file = File(root, name)
            if (!file.exists() && !File(file.path + ".bak").exists()) continue
            runCatching { ModuleHistoryReportJson.decode(readJson(file), vin) }.onSuccess { return it }
                .onFailure { event("module_report_read_failed", "Se conserva el informe original", it) }
        }
        return null
    }
    @Synchronized fun saveEcuInventory(inventory: List<LiveEcuInventory>) {
        val vin = requireNotNull(vehicleDescriptor?.vin)
        writeJson(File(root, "ecu-inventory-latest.json"), LiveEcuInventoryJson.encode(inventory, vin, Instant.now().toString()))
    }
    @Synchronized fun loadEcuInventory(): List<LiveEcuInventory> {
        val vin = vehicleDescriptor?.vin ?: return emptyList()
        val file = File(root, "ecu-inventory-latest.json")
        if (!file.exists() && !File(file.path + ".bak").exists()) return emptyList()
        return runCatching { LiveEcuInventoryJson.decode(readJson(file), vin) }
            .getOrElse { event("ecu_inventory_read_failed", "Se conserva el archivo original", it); emptyList() }
    }
    private fun JSONObject.optionalString(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null
    private fun JSONObject.optionalInt(key: String): Int? = if (has(key) && !isNull(key)) getInt(key) else null
    fun importIdentification(source: DiagnosticStore) {
        require(source !== this)
        val snapshot = synchronized(source) { source.root.walkTopDown().filter { it.isFile && !it.name.endsWith(".bak") && !it.name.endsWith(".new") }
            .map { it.relativeTo(source.root).invariantSeparatorsPath to it.readBytes() }.toList() }
        synchronized(this) {
            val destination = File(root, "identification/${UUID.randomUUID()}").apply { mkdirs() }
            snapshot.forEach { (name, bytes) -> File(destination, name).apply { parentFile?.mkdirs(); writeBytes(bytes) } }
            DiagnosticChanges.changed()
        }
    }
    companion object {
        private val IMMUTABLE_VICTRON_BLOCK = Regex("victron/bluetooth/[0-9A-F]{12}/blocks/[0-9a-f]{64}\\.json")
        private const val RUNTIME_CONTEXT_FILE = "runtime-context-latest.json"
        private const val GPS_HEADER = "utc,elapsed_ms,latitude,longitude,accuracy_m,speed_kmh,speed_accuracy_ms,fix_utc,altitude_wgs84_m,vertical_accuracy_m,altitude_msl_m,msl_accuracy_m,bearing_deg,bearing_accuracy_deg,provider,is_mock,elapsed_uncertainty_ns,extras_json\n"
    }
}
