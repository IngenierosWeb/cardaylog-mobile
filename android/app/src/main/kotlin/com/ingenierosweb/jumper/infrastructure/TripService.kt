package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.*

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ingenierosweb.jumper.JumperApplication
import com.ingenierosweb.jumper.MainActivity
import com.ingenierosweb.jumper.R
import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors

class TripService : Service() {
    companion object {
        const val CONNECT = "connect"
        const val CONNECT_OTHER = "connect_other"
        const val START = "start"
        const val STOP = "stop"
        const val AUTO = "auto"
        const val OBSERVE = "observe"
        const val RESET_CONSUMPTION = "reset_consumption"
        const val REFUELED = "refueled"
        const val APPLY_FUEL_ENGINE = "apply_fuel_engine"
        const val ACTION_SELECT_VEHICLE = "select_vehicle"
        const val ACTION_CONFIRM_VEHICLE = "confirm_vehicle"
        const val ACTION_SCAN_FAULTS = "scan_faults"
        const val EXTRA_VEHICLE_ID = "vehicle_id"
        const val EXTRA_IDENTITY_TOKEN = "identity_token"
        const val EXTRA_CONNECT_AFTER_SELECT = "connect_after_select"
        private const val CHANNEL = "journey"
        private const val NOTIFICATION = 1
    }
    private val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val repository get() = (application as JumperApplication).repository
    private val observationLease by lazy { ObservationLeaseStore(this) }
    private val connectionLoop = ConnectionLoop(scope)
    private val actions = Mutex()
    private var transport: BleElmTransport? = null
    private var connectionAddress: String? = null
    private var tripRecording: TripRecording? = null
    private var recordingIdentity: RecordingIdentity? = null
    private var lastChartBucket = -1L
    private var lastCheckpointMs = 0L
    private var rateStartedMs = 0L
    private var rateSamples = 0
    private var startedMs = 0L
    private var recordingAutomatic = false
    private var tripDisconnection: TripDisconnection? = null
    private var phoneDataNotBeforeMs = 0L
    private var lastVehicleReadingMs = 0L
    private var hadRealVehicleSession = false
    private var uploadHandedOff = false
    private var automatic = false
        set(value) {
            field = value
            repository.update { it.copy(observingAutomatically = value) }
        }
    private var foregroundMonitoring = false
    private var inspectingOther = false
    private var autoTripDetector = AutoTripDetector()
    private var lastTripPhase: TripPhase? = null
    private var autoPrompted = false
    private var explicitlyStopped = false
    private var startAfterIdentification = false
    private var scanRequested = false
    private var engineAvailable = false
    private var freshEcuIdentification: EcuIdentificationReport? = null
    @Volatile private var resolvedProtocol: ObdProtocol? = null
    private var resolvedDialect = ObdDialect.CLASSIC
    private var discoveryStartAfter: ObdProtocol? = null
    private var connectionSource = "Configuración del vehículo"
    private class VehicleStandby(message: String) : Exception(message)
    private val deferredEcuIdentification = mutableSetOf<String>()
    private val attemptedUdsIdentification = mutableSetOf<String>()
    private val attemptedFordModules = mutableSetOf<String>()
    @Volatile private var identificationResult: CompletableDeferred<Vehicle>? = null
    private val locationManager by lazy { getSystemService(LocationManager::class.java) }
    private val listener = LocationListener { location -> scope.launch { acceptLocation(location) } }
    private val sensors by lazy {
        TripSensors(this,
            sample = { kind, ms, values -> scope.launch {
                if (ms >= phoneDataNotBeforeMs && canRecordPhoneData()) repository.store.sensor(kind, ms, values)
            } },
            gnss = { used, visible -> repository.update { it.copy(satellitesUsed = used, satellitesVisible = visible) } },
            pressure = { value -> repository.update { it.copy(pressureHpa = value) } },
            battery = { percent -> repository.update { it.copy(phoneBatteryPercent = percent) } })
    }

    override fun onCreate() {
        super.onCreate()
        (application as com.ingenierosweb.jumper.JumperApplication).remote.serviceActive(true)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Registro de viajes", NotificationManager.IMPORTANCE_LOW)
        )
        scope.launch {
            while (isActive) {
                actions.withLock {
                    if (!repository.state.value.recording && repository.store.closeExpiredDisconnected()) repository.refreshHistory()
                    val current = repository.state.value
                    if (!current.interfaceVisible && !current.recording && !current.faultsBusy && !observationLease.open()) {
                        restUntilPresence()
                        return@launch
                    }
                    (application as com.ingenierosweb.jumper.JumperApplication).remote.gateway.pump(
                        repository.remoteSessionToken(), remoteParameterReadings(), SystemClock.elapsedRealtime())
                    if (repository.state.value.recording && tripDisconnection?.expired(SystemClock.elapsedRealtime()) == true) {
                        repository.store.event("auto_trip_stop", "Cinco minutos desconectado; el viaje termina en la pérdida de enlace")
                        finishTrip(reason = "vehicle_disconnected_timeout")
                        autoTripDetector = AutoTripDetector()
                        if (!repository.state.value.interfaceVisible) {
                            restUntilPresence()
                            return@launch
                        }
                    }
                    if (repository.state.value.recording && tripRecording != null) {
                        tripRecording?.tick(SystemClock.elapsedRealtime())
                        publishRecording()
                        captureChartPoint()
                        if (!repository.store.storageAvailable()) {
                            explicitlyStopped = true
                            finishTrip()
                            repository.error("Registro detenido: queda muy poco espacio. Tus viajes se conservan.")
                            stopSelf()
                            return@launch
                        }
                        if (repository.state.value.durationSeconds % 60L == 0L && !repository.state.value.demo) sensors.sampleBattery()
                        if (SystemClock.elapsedRealtime() - lastCheckpointMs >= 5_000) checkpointRecording()
                        val interrupted = tripDisconnection == null && recordingAutomatic && TripRecoveryPolicy.shouldArchiveUnknown(lastVehicleReadingMs, SystemClock.elapsedRealtime())
                        if (interrupted || (tripDisconnection == null && recordingAutomatic && tripRecording?.shouldFinishAfterLongStop(SystemClock.elapsedRealtime()) == true)) {
                            repository.store.event("auto_trip_stop", if (interrupted) "Treinta minutos sin RPM/velocidad ECU: registro interrumpido, sin afirmar motor apagado" else "Treinta minutos de parada observada; viaje guardado automáticamente")
                            finishTrip(interrupted, if (interrupted) "vehicle_signal_gap" else "observed_long_stop")
                            autoTripDetector = AutoTripDetector()
                            connectionLoop.stop(); transport?.close()
                            promote(foregroundMonitoring, "Esperando el siguiente viaje")
                            ensureConnection()
                        }
                    }
                    val observation = repository.state.value
                    if (automatic && !ObservationPolicy.shouldObserve(observation.interfaceVisible, observation.autoStart,
                            observation.monitoringPaused, observation.recording, observation.faultsBusy, observationLease.open())) {
                        automatic = false
                        foregroundMonitoring = false
                        connectionLoop.stop(); transport?.close(); stopSelf()
                        clearResolvedProtocol()
                    }
                }
                delay(1000)
            }
        }
        repository.store.event("service_start", "Servicio creado")
    }
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != null && intent.action !in setOf(CONNECT, CONNECT_OTHER, START, STOP, AUTO, OBSERVE,
                RESET_CONSUMPTION, REFUELED, ACTION_SELECT_VEHICLE, ACTION_CONFIRM_VEHICLE, ACTION_SCAN_FAULTS)) {
            if (!repository.state.value.recording && !repository.state.value.vehicleSessionActive) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == STOP) {
            repository.pauseObservation(true)
            repository.beginOperation(AppOperation.STOP_TRIP)
            connection(ConnectionPhase.DISCONNECTING, "Cerrando el enlace y guardando el viaje en el móvil.")
            scope.launch { actions.withLock {
                try {
                    engineAvailable = false
                    explicitlyStopped = true
                    automatic = false; foregroundMonitoring = false
                    startAfterIdentification = false
                    connectionLoop.stop(); transport?.close(); finishTrip()
                    connection(ConnectionPhase.DISCONNECTED, "Conexión cerrada. La observación automática está pausada hasta que vuelvas a conectar.")
                    repository.feedback("Desconectado. Los viajes y registros están guardados.")
                } finally {
                    releaseServiceOperations()
                    handoffVehicleSession()
                    stopSelfResult(startId)
                }
            } }
            return START_NOT_STICKY
        }
        if (!repository.state.value.interfaceVisible && !repository.state.value.recording && !observationLease.open()) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        try {
            val startPolicy = ServiceStartPolicy.forRequest(intent?.action,
                connectAfterSelect = intent?.getBooleanExtra(EXTRA_CONNECT_AFTER_SELECT, false) == true,
                recording = repository.state.value.recording && !repository.state.value.demo,
                locationGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION))
            if (startPolicy.foreground) {
                promote(startPolicy.location,
                    if (repository.state.value.recording) "Grabando viaje" else "Conectando con OpenDiag")
            }
        } catch (error: Exception) {
            repository.error("Android no permite iniciar la conexión. Revisa los permisos.", error)
            connection(ConnectionPhase.ERROR, "Android no permite iniciar el servicio. Revisa los permisos de Bluetooth y ubicación.")
            releaseServiceOperations()
            stopSelf(); return START_NOT_STICKY
        }
        scope.launch {
            actions.withLock {
                explicitlyStopped = false
                try {
                    when (intent?.action) {
                        ACTION_SELECT_VEHICLE -> {
                            discoveryStartAfter = null
                            inspectingOther = false
                            repository.pauseObservation(true)
                            connection(ConnectionPhase.DISCONNECTING, "Guardando el vehículo anterior antes de cambiar.")
                            connectionLoop.stop(); transport?.close(); finishTrip()
                            startAfterIdentification = false
                            repository.activateVehicle(checkNotNull(intent.getStringExtra(EXTRA_VEHICLE_ID)))
                            resumeSelectedVehicleEnergy()
                            autoTripDetector = AutoTripDetector()
                            repository.markIdentityConfirmed(false)
                            connection(ConnectionPhase.DISCONNECTED, "Vehículo seleccionado. Pulsa Conectar cuando estés junto a ese vehículo.")
                            repository.feedback("${repository.activeVehicle?.name}: vehículo seleccionado")
                            if (intent.getBooleanExtra(EXTRA_CONNECT_AFTER_SELECT, false)) {
                                resumeObservation()
                                foregroundMonitoring = granted(Manifest.permission.ACCESS_FINE_LOCATION)
                                automatic = true
                                ensureConnection()
                            } else stopSelfResult(startId)
                        }
                        ACTION_CONFIRM_VEHICLE -> {
                            val pending = identificationResult
                            check(pending != null && !pending.isCompleted) { "La identificación ha caducado; vuelve a conectar" }
                            val vehicle = repository.confirmVehicle(checkNotNull(intent.getStringExtra(EXTRA_IDENTITY_TOKEN)),
                                intent.getStringExtra(EXTRA_VEHICLE_ID), null)
                            connection(ConnectionPhase.CONFIGURING, "Vehículo confirmado. Preparando las consultas del motor.")
                            pending.complete(vehicle)
                        }
                        ACTION_SCAN_FAULTS -> {
                            check(repository.state.value.identityConfirmed && repository.state.value.connectionStatus.canReadFaults) { "Conecta y confirma el vehículo antes de leer sus fallos" }
                            if (scanRequested || repository.state.value.faultsBusy) return@withLock
                            scanRequested = true
                            repository.update { it.copy(faultsBusy = true, faultScanProgress = FaultScanProgress(0, 4, "Lectura solicitada. Esperando el turno de la consulta actual.")) }
                            connection(ConnectionPhase.READING_FAULTS, "Lectura en cola. Se completará la consulta actual antes de empezar.")
                        }
                        REFUELED -> {
                            tripRecording?.restartTankComparison()
                            publishRecording()
                            checkpointRecording()
                            repository.store.event("tank_window_after_refuel", "Nueva base del aforador tras repostar; se conservan viaje y tramo")
                        }
                        RESET_CONSUMPTION -> resetConsumptionSegment()
                        null -> if (!repository.state.value.monitoringPaused) { automatic = true; ensureConnection() } else stopSelf()
                        START -> {
                            discoveryStartAfter = null
                            resumeObservation()
                            val wasWaitingForVoltage = automatic && !foregroundMonitoring && !repository.state.value.recording
                            foregroundMonitoring = true
                            automatic = true
                            if (wasWaitingForVoltage) {
                                connectionLoop.stop(); transport?.close()
                            }
                            startAfterIdentification = true
                            if (repository.state.value.identityConfirmed && tripRecording == null) {
                                if (!recoverTrip()) beginTrip()
                                startAfterIdentification = false
                            }
                            ensureConnection()
                        }
                        OBSERVE -> {
                            if (!repository.state.value.monitoringPaused) {
                                foregroundMonitoring = true
                                automatic = true
                                ensureConnection()
                            }
                        }
                        AUTO -> {
                            if (repository.state.value.autoStart && !repository.state.value.monitoringPaused && !repository.state.value.recording) {
                                automatic = true; autoPrompted = false
                                ensureConnection()
                            }
                        }
                        CONNECT -> {
                            discoveryStartAfter = null
                            inspectingOther = false
                            deferredEcuIdentification.clear()
                            attemptedUdsIdentification.clear()
                            attemptedFordModules.clear()
                            resumeObservation()
                            val wasWaitingForVoltage = automatic && !foregroundMonitoring && !repository.state.value.recording
                            foregroundMonitoring = granted(Manifest.permission.ACCESS_FINE_LOCATION)
                            automatic = true
                            autoPrompted = false
                            if (wasWaitingForVoltage) { connectionLoop.stop(); transport?.close() }
                            ensureConnection()
                        }
                        APPLY_FUEL_ENGINE -> {
                            check(!repository.state.value.recording) { "Detén el viaje antes de corregir el motor" }
                            connectionLoop.stop(); transport?.close(); clearResolvedProtocol()
                            deferredEcuIdentification.clear()
                            ensureConnection()
                        }
                        CONNECT_OTHER -> {
                            discoveryStartAfter = null
                            check(!repository.state.value.faultsBusy) { "Finaliza la lectura antes de cambiar de vehículo" }
                            connectionLoop.stop(); transport?.close(); finishTrip(); clearResolvedProtocol()
                            repository.beginVehicleDiscovery()
                            inspectingOther = true
                            deferredEcuIdentification.clear()
                            attemptedUdsIdentification.clear()
                            attemptedFordModules.clear()
                            resumeObservation()
                            foregroundMonitoring = granted(Manifest.permission.ACCESS_FINE_LOCATION)
                            automatic = true
                            startAfterIdentification = false
                            ensureConnection()
                        }
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    repository.error(error.message ?: "No se pudo completar la acción", error)
                    if (!repository.state.value.vehicleSessionActive) connection(ConnectionPhase.ERROR, error.message)
                    if (intent?.action == START) repository.endOperation(AppOperation.START_TRIP)
                    if (intent?.action == CONNECT_OTHER) repository.endOperation(AppOperation.VEHICLE_DISCOVERY)
                    if (intent?.action == ACTION_SCAN_FAULTS) {
                        repository.endOperation(AppOperation.SCAN_FAULTS)
                        repository.update { it.copy(faultsBusy = false) }
                    }
                } finally {
                    when (intent?.action) {
                        ACTION_SELECT_VEHICLE -> repository.endOperation(AppOperation.VEHICLE_SWITCH)
                        ACTION_CONFIRM_VEHICLE -> repository.endOperation(AppOperation.VEHICLE_CONFIRM)
                    }
                }
            }
        }
        return START_STICKY
    }
    private fun resetConsumptionSegment() {
        if (!repository.state.value.recording) return
        val cutMs = SystemClock.elapsedRealtime()
        val recording = checkNotNull(tripRecording)
        recording.resetSegment(cutMs)
        publishRecording()
        repository.store.event("consumption_segment_reset", TripConsumptionJson.counters(recording.snapshot.consumptionBaseline)
            .put("cut_elapsed_ms", cutMs).put("fuel_prefix_pending", true).toString())
        checkpointRecording()
        repository.update { it.copy(message = "Tramo reiniciado. El viaje y sus datos se conservan.") }
    }

    private suspend fun ensureConnection() {
        if (repository.activeVehicle == null && !inspectingOther) {
            connection(ConnectionPhase.DISCONNECTED, "Abre una ficha del Garaje o pulsa Conectar otro vehículo para identificarlo automáticamente.")
            repository.endOperation(AppOperation.START_TRIP)
            return
        }
        val address = repository.state.value.linkedAddress ?: run {
            connection(ConnectionPhase.DISCONNECTED, "Primero vincula tu adaptador Bluetooth desde el control de conexión.")
            repository.endOperation(AppOperation.START_TRIP)
            if (!repository.state.value.recording) stopSelf()
            return
        }
        if (connectionAddress != null && connectionAddress != address) {
            connectionLoop.stop()
            transport?.close()
        }
        connectionAddress = address
        connectionLoop.startIfIdle {
            var attempts = 0
            while (isActive && canKeepObserving() && (attempts < 4 || repository.state.value.recording || (automatic && (foregroundMonitoring || repository.state.value.autoStart)))) {
                val attemptAddress = repository.state.value.linkedAddress ?: break
                connectionAddress = attemptAddress
                val discovery = repository.discoveryStore()
                lateinit var link: BleElmTransport
                link = BleElmTransport(this@TripService, repository, discovery) {
                    scope.launch {
                        // GATT callbacks run outside the recording's serial dispatcher.
                        if (transport === link) {
                            markTripDisconnected()
                            clearResolvedProtocol()
                            identificationResult?.completeExceptionally(IllegalStateException("BLE desconectado durante la identificación"))
                        }
                    }
                }
                transport = link
                try {
                    engineAvailable = false
                    clearResolvedProtocol()
                    repository.markIdentityConfirmed(false)
                    val target = checkNotNull(SelectConnectionTarget.forRequest(repository.activeVehicle, inspectingOther))
                    if (inspectingOther) repository.beginOperation(AppOperation.VEHICLE_DISCOVERY)
                    connection(ConnectionPhase.CONNECTING, "Buscando tu adaptador. Mantén el móvil cerca del vehículo.", attempts + 1)
                    repository.update { it.copy(demo = false) }
                    link.connect(attemptAddress)
                    connection(ConnectionPhase.CONFIGURING, "Bluetooth listo. Configurando el protocolo de este vehículo.")
                    val firmware = link.request("ATI").trim()
                    discovery.event("adapter_firmware", firmware)
                    repository.update { it.copy(adapterFirmware = firmware, adapterFirmwareReadUtc = java.time.Instant.now().toString()) }
                    val actualProtocol = if (target.protocol == ObdProtocol.AUTO || target.profile == VehicleProfile.STANDARD) {
                        val detection = ExchangeDeadline.run(180_000, "La búsqueda automática agotó su tiempo. Puedes reintentar sin cambiar protocolos.") { DetectObdProtocol().execute(
                            onProgress = { connection(ConnectionPhase.CONFIGURING, it) },
                            preferredProtocol = repository.activeVehicle?.let(repository::preferredConnectionProtocol),
                            startAfter = discoveryStartAfter,
                            onCandidateStarted = { discoveryStartAfter = it },
                            exchange = { command -> link.request(command, if (command == "0100") 45_000 else 10_000) }) }
                        resolvedDialect = detection.dialect
                        connectionSource = detection.source
                        discovery.event("protocol_detection", org.json.JSONObject().put("status", detection.status.name)
                            .put("protocol", detection.protocol?.name).put("source", detection.source).put("detail", detection.detail).toString())
                        if (detection.status == ProtocolDetectionStatus.NO_ECU) throw VehicleStandby(detection.detail)
                        val detected = detection.protocol
                        if (detection.status != ProtocolDetectionStatus.DETECTED || detected == null) {
                            connection(ConnectionPhase.ERROR, detection.detail + " Puedes elegir un protocolo conocido en Editar vehículo.")
                            repository.feedback(detection.detail)
                            break
                        }
                        discoveryStartAfter = null
                        detected.also { protocol -> configureStandard(link, protocol, reset = false) }
                    } else target.protocol.also { configureStandard(link, it) }
                    resolvedProtocol = actualProtocol
                    link.publishProtocol(actualProtocol,
                        connectionSource)
                    connection(ConnectionPhase.IDENTIFYING, "Leyendo el VIN antes de abrir los registros del vehículo.")
                    val identification = awaitVehicleVin(link, target, actualProtocol, discovery, verifying = false)
                    val vins = identification.vins
                    val vehicle = identifyVehicle(link, vins)
                    hadRealVehicleSession = true
                    uploadHandedOff = false
                    inspectingOther = false
                    if (vehicle.profile != VehicleProfile.STANDARD && vehicle.protocol != ObdProtocol.AUTO && vehicle.protocol != actualProtocol) {
                        repository.markIdentityConfirmed(false)
                        link.close(); clearResolvedProtocol()
                        connection(ConnectionPhase.CONFIGURING, "Vehículo identificado. Aplicando su protocolo guardado y comprobando de nuevo el VIN.")
                        continue
                    }
                    repository.adoptDiscovery(discovery)
                    link.attachDiagnostics(repository.store)
                    link.confirmIdentity(vehicle, actualProtocol,
                        connectionSource)
                    resumeConnectedTrip()
                    repository.rememberConnection(actualProtocol, resolvedDialect.name)
                    repository.endOperation(AppOperation.VEHICLE_DISCOVERY)
                    if (tripRecording == null) {
                        val restored = recoverTrip()
                        if (!restored && startAfterIdentification) beginTrip()
                    }
                    startAfterIdentification = false
                    if (resolvedDialect == ObdDialect.CLASSIC) readEcuIdentification(link, vehicle)
                    if (vehicle.profile == VehicleProfile.JUMPER_DCU102) {
                        configureManufacturer(link)
                        if (!awaitEngineSession(link)) break
                    } else {
                        connection(ConnectionPhase.CONFIGURING, "Comprobando qué datos anuncia la ECU del motor.")
                        pollStandard(link, vehicle, vins)
                        if (automatic && (foregroundMonitoring || repository.state.value.autoStart)) {
                            link.close(); repository.markIdentityConfirmed(false)
                            waitBeforeReconnect(30, attempts + 1, "Sin viaje detectado. El adaptador descansa entre comprobaciones.", resting = true); continue
                        }
                        break
                    }
                    val observationStart = SystemClock.elapsedRealtime()
                    attempts = 0
                    var cycle = 0
                    var missingFastReadings = 0
                    val unsupported = mutableSetOf<String>()
                    val rejected = mutableMapOf<String, Int>()
                    var lastIdentityCheck = SystemClock.elapsedRealtime()
                    repository.update { it.copy(unsupportedSignals = emptySet()) }
                    while (isActive) {
                        check(VehicleConnection.matches(vehicle, repository.activeVehicle)) { "La identidad o el protocolo del vehículo han cambiado; vuelve a conectar" }
                        if (scanRequested) {
                            configureStandard(link, protocolFor(vehicle), reset = false)
                            scanFaults(link, vehicle)
                            configureManufacturer(link)
                            if (!awaitEngineSession(link)) break
                        }
                        if (SystemClock.elapsedRealtime() - lastIdentityCheck >= 60_000) {
                            configureStandard(link, protocolFor(vehicle), reset = false)
                            verifyIdentity(link, vehicle, vins)
                            configureManufacturer(link)
                            if (!awaitEngineSession(link)) break
                            lastIdentityCheck = SystemClock.elapsedRealtime()
                        }
                        val medium = (listOf("21BD", "2159", "21A0", "21A2", "2152", "2167") +
                            if (repository.state.value.tankSettings.sensorTrusted) listOf("2143") else emptyList())
                            .filter { it in EngineProtocol.commands && it !in unsupported }
                        val slow = EngineProtocol.commands.drop(4).filter { it !in medium && it !in unsupported }
                        val commands = EngineProtocol.commands.take(4).filter { it !in unsupported } +
                            listOfNotNull(medium.getOrNull(if (medium.isEmpty()) 0 else cycle % medium.size),
                                slow.getOrNull(if (slow.isEmpty()) 0 else cycle % slow.size))
                        cycle++
                        for (command in commands.distinct()) {
                            val response = link.request(command + "1")
                            val negative = EngineProtocol.negativeResponseCode(command, response)
                            if (negative in listOf(0x12, 0x31)) {
                                rejected[command] = (rejected[command] ?: 0) + 1
                                if ((rejected[command] ?: 0) >= 3 && unsupported.add(command)) {
                                    repository.store.event("signal_unavailable", "$command rechazada tres veces (NRC $negative); se omite hasta reconectar")
                                    repository.update { it.copy(unsupportedSignals = unsupported.toSet()) }
                                }
                            } else if (negative == null) rejected.remove(command)
                            val readings = EngineProtocol.decodeAll(command, response, SystemClock.elapsedRealtime())
                            readings.forEach { acceptReading(it) }
                            if (command in EngineProtocol.commands.take(4)) {
                                if (readings.isEmpty()) missingFastReadings++ else missingFastReadings = 0
                                if (missingFastReadings >= 8) {
                                    repository.store.event("engine_session_lost", "Ocho consultas rápidas consecutivas sin lecturas; se reabre sesión en el mismo BLE")
                                    if (!awaitEngineSession(link)) return@startIfIdle
                                    missingFastReadings = 0
                                }
                            }
                            delay(30)
                        }
                        if (commands.isEmpty()) delay(1000)
                        if (idleLinkShouldRest() && SystemClock.elapsedRealtime() - observationStart > 60_000) {
                            repository.store.event("idle_disconnect", "Sin viaje tras 60 s; se libera la sesión de diagnóstico para permitir reposo")
                            connection(ConnectionPhase.WAITING_START, "Sin viaje tras un minuto. El adaptador puede entrar en reposo.")
                            if (automatic) break
                            stopSelf(); break
                        }
                    }
                    if (automatic && (foregroundMonitoring || repository.state.value.autoStart) && !repository.state.value.recording) {
                        link.close(); repository.markIdentityConfirmed(false)
                        waitBeforeReconnect(30, attempts + 1, "Esperando el siguiente arranque.", resting = true); continue
                    }
                    break
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    if (error is VehicleStandby || error is VinStillPending) {
                        engineAvailable = false
                        repository.markIdentityConfirmed(false)
                        link.close()
                        clearResolvedProtocol()
                        repository.store.event("vehicle_standby", error.message ?: "Esperando datos del vehículo")
                        waitBeforeReconnect(60, 0, error.message ?: "Vehículo en espera; el adaptador descansa entre comprobaciones.", resting = true)
                        continue
                    }
                    repository.markIdentityConfirmed(false)
                    engineAvailable = false
                    attempts++
                    repository.store.event("connection_retry", "Intento $attempts: ${error.message}", error)
                    link.close()
                    val willRetry = canKeepObserving() && (attempts < 4 || repository.state.value.recording ||
                        (automatic && (foregroundMonitoring || repository.state.value.autoStart)))
                    if (willRetry) waitBeforeReconnect(((2500L * attempts).coerceAtMost(30_000) / 1000).toInt(), attempts + 1,
                        error.message ?: "Se ha perdido la conexión Bluetooth")
                    else connection(ConnectionPhase.ERROR, "No se pudo conectar tras $attempts intentos. ${error.message.orEmpty()} Pulsa Reintentar o revisa contacto y Bluetooth.")
                } finally {
                    markTripDisconnected()
                    link.close()
                    clearResolvedProtocol()
                    engineAvailable = false
                    identificationResult?.cancel(); identificationResult = null
                    repository.markIdentityConfirmed(false)
                    repository.update { it.copy(faultsBusy = false, ecuIdentificationBusy = false, identification = null, vehicleSessionActive = false) }
                    scanRequested = false
                    repository.endOperation(AppOperation.SCAN_FAULTS)
                    repository.endOperation(AppOperation.VEHICLE_DISCOVERY)
                }
            }
            if (attempts >= 4) {
                connection(ConnectionPhase.ERROR, "No hay respuesta del adaptador o del motor. Revisa Bluetooth y contacto antes de reintentar.")
                if (!repository.state.value.recording) stopSelf()
            }
            if (!repository.state.value.recording) repository.endOperation(AppOperation.START_TRIP)
        }
    }
    private suspend fun readEcuIdentification(link: BleElmTransport, vehicle: Vehicle) {
        val vin = checkNotNull(vehicle.vin)
        val targetStore = repository.store
        if (vin in deferredEcuIdentification) return
        repository.update { it.copy(ecuIdentificationBusy = true, ecuIdentificationError = null) }
        link.ecuIdentificationProfile = vehicle.profile
        try {
            val report = ExchangeDeadline.run(30_000, "La identificación de centralitas superó el tiempo de espera") {
                ReadEcuIdentification().execute(vehicle.profile, protocolFor(vehicle), java.time.Instant.now().toString(),
                    request = { command -> link.request(command, 8_000) },
                    onProgress = { detail -> connection(ConnectionPhase.CONFIGURING, detail) })
            }
            check(VehicleConnection.matches(vehicle, repository.activeVehicle) && repository.state.value.identityConfirmed)
            freshEcuIdentification = report
            repository.inVehicleContext(vehicle.id, targetStore) {
                targetStore.saveEcuIdentification(report)
                targetStore.event("ecu_identification", EcuIdentificationJson.encode(report, vin).toString())
                repository.update { it.copy(ecuIdentification = report) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            deferredEcuIdentification += vin
            repository.store.event("ecu_identification_deferred", "No se repetirá esta consulta opcional durante la reconexión automática; VIN=$vin", failure)
            repository.update { it.copy(ecuIdentificationError = "No se completaron las referencias de centralita. Se recuperará la conexión de viaje sin repetir esta consulta. Conectar de nuevo permite reintentarlo.") }
            throw failure
        } finally {
            link.ecuIdentificationProfile = null
            repository.update { it.copy(ecuIdentificationBusy = false) }
        }
    }

    private suspend fun requestPhysical(link: BleElmTransport, vehicle: Vehicle, header: String, command: String, timeout: Long = 10_000): String {
        link.faultTargetHeader = header
        try {
            link.request(header)
            return link.request(command, timeout)
        } finally {
            link.faultTargetHeader = null
            val restored = link.request(protocolFor(vehicle).header)
            check(restored.replace('>', '\n').split('\r', '\n').any { it.trim() == "OK" }) {
                "El adaptador no confirmó la restauración de la dirección funcional; vuelve a conectar"
            }
        }
    }

    private suspend fun readUdsIdentification(link: BleElmTransport, vehicle: Vehicle, force: Boolean) {
        val vin = requireNotNull(vehicle.vin)
        val targetStore = repository.store
        val ecus = repository.state.value.ecuInventory.map { it.ecu }
        if (ecus.isEmpty() || !force && vin in attemptedUdsIdentification) return
        attemptedUdsIdentification += vin
        repository.update { it.copy(ecuIdentificationBusy = true, ecuIdentificationError = null) }
        try {
            val result = ExchangeDeadline.run(65_000, "La identificación UDS superó su tiempo disponible") {
                ReadDetectedEcuIdentification().execute(java.time.Instant.now().toString(), protocolFor(vehicle), ecus,
                    onProgress = { completed, total, detail ->
                        repository.update { it.copy(faultScanProgress = FaultScanProgress(completed, total, detail)) }
                    }) { header, command -> requestPhysical(link, vehicle, header, command, 4_000) }
            }
            check(VehicleConnection.matches(vehicle, repository.activeVehicle) && repository.state.value.identityConfirmed)
            repository.inVehicleContext(vehicle.id, targetStore) {
                val previous = repository.state.value.ecuIdentification
                val keepPrevious = result.report.fields.isEmpty() && !previous?.fields.isNullOrEmpty()
                if (!keepPrevious) targetStore.saveEcuIdentification(result.report)
                targetStore.event("uds_ecu_identification", EcuIdentificationJson.encode(result.report, vin).toString())
                repository.update { it.copy(ecuIdentification = if (keepPrevious) previous else result.report,
                    ecuIdentificationError = if (result.report.fields.size < ecus.size * UdsEcuIdentityProtocol.commands.size)
                        "Identificación parcial: algunas centralitas no han entregado su nombre o referencias." else null) }
            }
            result.communicationFailure?.let { throw it }
        } finally {
            repository.update { it.copy(ecuIdentificationBusy = false) }
        }
    }

    private suspend fun configureStandard(link: BleElmTransport, protocol: ObdProtocol, reset: Boolean = true) {
        link.manufacturerProfileEnabled = false
        val commands = if (reset) StandardObdProtocol.initialization(protocol) else listOf(protocol.command, protocol.header)
        for (command in commands) {
            val answer = link.request(command)
            val configured = if (command == "ATZ") Regex("ELM327|STN[0-9]+|OPENDIAG", RegexOption.IGNORE_CASE).containsMatchIn(answer)
                else answer.split('\r', '\n').any { it.trim() == "OK" }
            check(configured) { "Configuración rechazada: $command" }
        }
    }

    private fun protocolFor(vehicle: Vehicle): ObdProtocol = (resolvedProtocol ?: vehicle.protocol).also {
        check(it != ObdProtocol.AUTO) { "El protocolo de esta conexión todavía no está identificado" }
    }

    private fun clearResolvedProtocol() {
        freshEcuIdentification = null
        tripRecording?.breakFuelInterval()
        tripRecording?.breakDistanceInterval()
        repository.update { it.copy(fuelConnectionIdentity = null, confirmedFuelEngine = null,
            fuelSelectionStatus = "Esperando identificación y validación de consumo de esta conexión") }
        resolvedProtocol = null
        resolvedDialect = ObdDialect.CLASSIC
        connectionSource = "Configuración del vehículo"
        repository.update { it.copy(detectedProtocol = null, protocolDetectionSource = null) }
    }

    private fun markTripDisconnected() {
        if (!repository.state.value.recording || repository.state.value.demo || tripDisconnection != null) return
        val loss = TripDisconnection(SystemClock.elapsedRealtime(), System.currentTimeMillis())
        tripDisconnection = loss
        tripRecording?.disconnect(loss.elapsedMs)
        publishRecording()
        repository.store.event("trip_connection_lost", "El registro queda congelado hasta reconectar; cierre a los cinco minutos")
        checkpointRecording()
    }

    private fun resumeConnectedTrip() {
        val loss = tripDisconnection ?: return
        if (!loss.canResume(SystemClock.elapsedRealtime())) {
            finishTrip(reason = "vehicle_disconnected_timeout")
            return
        }
        tripRecording?.resumeAfterDisconnect()
        phoneDataNotBeforeMs = SystemClock.elapsedRealtime()
        tripDisconnection = null
        repository.store.event("trip_connection_restored", "Mismo vehículo confirmado antes de cinco minutos; se conserva el trayecto")
        checkpointRecording()
    }

    private suspend fun configureManufacturer(link: BleElmTransport) {
        link.manufacturerProfileEnabled = true
        for (command in listOf("ATSP5", "ATSH8110F1")) {
            check(link.request(command).split('\r', '\n').any { it.trim() == "OK" }) { "No se puede abrir el perfil DCU102" }
        }
    }

    private suspend fun identifyVehicle(link: BleElmTransport, vins: Set<String>): Vehicle {
        val vin = VinIdentity.requireSingle(vins)
        val known = repository.vehicles.findByVin(vin)
        if (known != null) {
            if (known.id != repository.activeVehicle?.id) {
                finishTrip()
                repository.activateVehicle(known.id)
                resumeSelectedVehicleEnergy()
                autoTripDetector = AutoTripDetector()
            }
            return known
        }
        // Unidentified samples and locations can never extend the previous vehicle's journey.
        finishTrip()
        autoTripDetector = AutoTripDetector()
        val token = java.util.UUID.randomUUID().toString()
        val pending = CompletableDeferred<Vehicle>()
        identificationResult = pending
        link.offerIdentification(VehicleIdentification(token, setOf(vin),
            "VIN leído del vehículo: confirma una visita o vincúlalo a un vehículo sin VIN."))
        repository.endOperation(AppOperation.VEHICLE_DISCOVERY)
        connection(ConnectionPhase.AWAITING_VEHICLE, "Confirma qué vehículo está conectado en Garaje. No se grabarán datos hasta confirmarla.")
        promote(false, "Vehículo pendiente de confirmar")
        return pending.await()
    }

    /** Only an explicit selection or newly verified VIN authorizes this handoff, never boot. */
    private fun resumeSelectedVehicleEnergy() {
        val app = application as JumperApplication
        if (!energyBluetoothGranted(this) || app.energy.enabled().isEmpty()) return
        ObservationLeaseStore(this, "energy").rearm()
        runCatching {
            ContextCompat.startForegroundService(this, Intent(this, EnergyMonitorService::class.java))
        }.onFailure {
            AppDebugLog.record(this, "energy_start_rejected", "Android no permitió iniciar la energía del vehículo seleccionado", it)
        }
    }

    private suspend fun scanFaults(link: BleElmTransport, vehicle: Vehicle) {
        tripRecording?.breakFuelInterval()
        check(repository.state.value.identityConfirmed) { "Confirma el vehículo antes de leer sus averías" }
        val targetStore = repository.store
        val requestedByUser = scanRequested
        scanRequested = false
        val total = if (resolvedDialect == ObdDialect.UDS) repository.state.value.ecuInventory.size.coerceAtLeast(1) + 1
            else if (vehicle.profile == VehicleProfile.JUMPER_DCU102) 5 else 4
        connection(ConnectionPhase.READING_FAULTS, "Consultando averías. Puedes cancelar y desconectar.")
        repository.update { it.copy(faultsBusy = true, faultScanProgress = FaultScanProgress(0, total, "Preparando lectura")) }
        try {
            if (resolvedDialect == ObdDialect.UDS) readUdsIdentification(link, vehicle, requestedByUser)
            val result = ExchangeDeadline.run(100_000, "La lectura de averías superó el tiempo disponible; vuelve a conectar") {
                if (resolvedDialect == ObdDialect.UDS) {
                    ReadDetectedEcuFaults().execute(java.time.Instant.now().toString(), protocolFor(vehicle),
                        repository.state.value.ecuInventory.map { it.ecu },
                        onProgress = { progress -> repository.update { it.copy(faultScanProgress = progress) } }) { header, command ->
                        if (header == null) link.request(command, 10_000)
                        else requestPhysical(link, vehicle, header, command)
                    }
                } else ReadVehicleFaults().execute(vehicle.profile, java.time.Instant.now().toString(),
                    prepareManufacturer = {
                        configureManufacturer(link)
                        checkEngineSession(link, maxAttempts = 1, readingFaults = true).also { engineAvailable = it.ready }
                    },
                    onProgress = { progress -> repository.update { it.copy(faultScanProgress = progress) } },
                ) { command -> link.request(command, 10_000) }
            }
            repository.inVehicleContext(vehicle.id, targetStore) {
                // Completed replies belong to this vehicle even when GATT drops afterwards.
                targetStore.saveFaultReport(result.report)
                repository.update { it.copy(faultReport = result.report) }
            }
            val incomplete = result.report.categories.count { it.status != FaultStatus.OK } + if (result.report.milOn == null) 1 else 0
            repository.feedback(if (incomplete == 0)
                "Lectura guardada. ${result.report.categories.sumOf { it.codes.size }} códigos recibidos."
                else "Lectura guardada con $incomplete consultas sin resultado completo. Revisa las categorías.")
            result.communicationFailure?.let { engineAvailable = false; throw it }
            readFordModules(link, vehicle, requestedByUser)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            repository.feedback("La lectura de averías no terminó completamente: ${error.message.orEmpty()}")
            throw error
        } finally {
            if (repository.state.value.identityConfirmed)
                connection(ConnectionPhase.CONFIGURING, "Lectura terminada. Restableciendo los datos del motor.")
            repository.update { it.copy(faultsBusy = false) }
            repository.endOperation(AppOperation.SCAN_FAULTS)
        }
    }

    private suspend fun readFordModules(link: BleElmTransport, vehicle: Vehicle, force: Boolean) {
        val vin = vehicle.vin ?: return
        if (!FordFiestaModuleProtocol.supportsVin(vin) || protocolFor(vehicle) != ObdProtocol.CAN11_500 ||
            resolvedDialect != ObdDialect.CLASSIC || !force && vin in attemptedFordModules) return
        check(repository.state.value.identityConfirmed && VehicleConnection.matches(vehicle, repository.activeVehicle))
        attemptedFordModules += vin
        val targetStore = repository.store
        repository.update { it.copy(fordModulesBusy = true, fordModulesError = null) }
        connection(ConnectionPhase.READING_FAULTS, "Consultando motor, cuadro, ABS, airbag y carrocería del Fiesta.")
        try {
            val result = ReadFordFiestaModules().execute(java.time.Instant.now().toString(),
                onProgress = { progress -> repository.update { it.copy(faultScanProgress = progress) } }) { target, command ->
                check(repository.state.value.identityConfirmed && VehicleConnection.matches(vehicle, repository.activeVehicle)) {
                    "El vehículo ha cambiado durante la lectura Ford"
                }
                link.fordModuleTarget = target
                link.request(command, if (target.id == "IPC" && command in FordIpcFaultProtocol.commands) 65_000 else 5_000)
            }
            repository.inVehicleContext(vehicle.id, targetStore) {
                targetStore.saveFordModuleReport(result.report)
                repository.update { it.copy(fordModuleReport = result.report,
                    fordModulesError = if (result.report.modules.any { module -> !module.ecuResponded || module.status != FaultStatus.OK })
                        "Lectura parcial: consulta el resultado de cada módulo. Sin respuesta no significa ausente ni sin averías." else null) }
            }
            result.communicationFailure?.let { throw it }
            // A reset clears CAN filters and K-line timing; verify the same VIN before resuming telemetry.
            link.fordModuleTarget = null
            configureStandard(link, ObdProtocol.CAN11_500)
            verifyIdentity(link, vehicle, setOf(vin))
            check(StandardObdProtocol.hasData("0100", requestStandard(link, "0100"))) {
                "Lectura Ford guardada; el motor no ha confirmado la recuperación del canal CAN"
            }
        } catch (failure: Exception) {
            engineAvailable = false
            link.close()
            if (failure !is CancellationException) repository.update { it.copy(fordModulesError =
                "La lectura Ford no se completó o no se pudo restablecer el motor. Los resultados recibidos se conservan; vuelve a conectar.") }
            throw failure
        } finally {
            link.fordModuleTarget = null
            repository.update { it.copy(fordModulesBusy = false) }
        }
    }

    private suspend fun verifyIdentity(link: BleElmTransport, vehicle: Vehicle, initialVins: Set<String>) {
        connection(ConnectionPhase.VERIFYING, "Comprobando que sigue conectado el mismo vehículo.")
        val probe = repository.discoveryStore()
        repository.markIdentityConfirmed(false)
        link.attachDiagnostics(probe)
        val current = awaitVehicleVin(link, VehicleConnectionTarget(vehicle.profile, vehicle.protocol), protocolFor(vehicle), probe, verifying = true).vins
        val expected = vehicle.vin?.let(::setOf) ?: initialVins
        if (current.isNotEmpty() && current != expected) {
            finishTrip()
            repository.update { it.copy(readings = emptyMap(), gpsSpeed = null) }
            throw IllegalStateException("Ha cambiado la identidad del vehículo; se cierra el viaje antes de reconectar")
        }
        repository.adoptDiscovery(probe)
        link.attachDiagnostics(repository.store)
        link.confirmIdentity(vehicle, protocolFor(vehicle), "VIN vuelto a leer en el mismo enlace")
        if (engineAvailable) connection(ConnectionPhase.READY, "Vehículo verificado. Se reanuda la captura de datos.")
    }

    private suspend fun awaitVehicleVin(link: BleElmTransport, vehicle: VehicleConnectionTarget, protocol: ObdProtocol, diagnostics: DiagnosticStore,
        verifying: Boolean): VinReadResult = AwaitVehicleVin().execute(
        read = { readVehicleVin(link, vehicle, protocol, diagnostics, verifying) },
        onPending = { result, attempt ->
            repository.markIdentityConfirmed(false)
            repository.update { it.copy(identification = null, readings = emptyMap(), gpsSpeed = null) }
            repository.endOperation(AppOperation.START_TRIP)
            val detail = when {
                result.vins.size > 1 -> "Las centralitas han devuelto VIN distintos; no se asignarán datos a ningún vehículo."
                result.ecuResponded -> "Hay comunicación con la ECU, pero todavía no ha devuelto un VIN válido. El vehículo sigue sin identificar."
                else -> "El adaptador está conectado, pero falta leer el VIN. Es normal que no haya respuesta con el contacto quitado."
            }
            connection(if (result.ecuResponded) ConnectionPhase.VIN_UNAVAILABLE else ConnectionPhase.WAITING_VIN,
                "$detail Se volverá a buscar automáticamente tras 30 segundos.")
            diagnostics.event("vin_pending", org.json.JSONObject().put("attempt", attempt).put("reason", result.reason)
                .put("conflicting_vins", result.vins.size > 1).put("ecu_responded", result.ecuResponded).toString())
        },
        wait = { link.awaitRetry(30_000) },
        shouldRelease = { idleLinkShouldRest() },
    )

    private suspend fun readVehicleVin(link: BleElmTransport, vehicle: VehicleConnectionTarget, protocol: ObdProtocol, diagnostics: DiagnosticStore,
        verifying: Boolean): VinReadResult {
        val phase = if (verifying) ConnectionPhase.VERIFYING else ConnectionPhase.IDENTIFYING
        link.manufacturerProfileEnabled = false
        if (vehicle.profile == VehicleProfile.JUMPER_DCU102) engineAvailable = false
        try {
            val result = ExchangeDeadline.run(180_000, "La búsqueda del VIN no ha terminado en tres minutos") {
                ReadVehicleVin().execute(vehicle.profile, protocol,
                    onProgress = { detail -> connection(phase, detail) },
                    setAccess = { access -> link.vinAccess = access },
                ) { command -> link.request(command, 20_000) }
            }
            diagnostics.event("vin_identification", org.json.JSONObject()
                .put("source", result.source?.name).put("vins", org.json.JSONArray(result.vins.toList()))
                .put("reason", result.reason).put("ecu_responded", result.ecuResponded)
                .put("commands", org.json.JSONArray(result.attempted)).toString())
            if (result.vins.isNotEmpty()) connection(phase, when (result.source) {
                VinSource.NBC_X250 -> "VIN leído del Body Computer NBC. Comunicación del motor restaurada."
                VinSource.UDS_F190 -> "VIN leído mediante identificación UDS F190."
                VinSource.KWP_IDENTIFICATION -> "VIN leído mediante identificación KWP."
                else -> "VIN leído mediante OBD estándar."
            })
            return result
        } finally {
            link.vinAccess = null
        }
    }

    private suspend fun requestStandard(link: BleElmTransport, command: String): String =
        ObdDataProtocol.standardResponse(command,
            link.request(ObdDataProtocol.command(command, resolvedDialect)), resolvedDialect)

    private suspend fun pollStandard(link: BleElmTransport, vehicle: Vehicle, initialVins: Set<String>) {
        val liveEcus = LiveEcuSession()
        val fuelStore = repository.automaticFuelStore()
        val calibrations = freshEcuIdentification?.fields.orEmpty().filter { it.key == "calibration_id" }
            .groupBy { it.ecu }.mapValues { (_, fields) -> fields.map { it.value }.distinct().sorted().joinToString("|") }
        fun identity(ecu: String) = FuelConnectionIdentity(checkNotNull(vehicle.vin), protocolFor(vehicle).name,
            resolvedDialect.name, ecu, calibrations[ecu].orEmpty())
        val engineIdentity = calibrations.keys.sorted().map(::identity).firstOrNull {
            fuelStore.engine(it) != null
        }
        val engine = engineIdentity?.let(fuelStore::engine)
        var preferred = calibrations.keys.sorted().map(::identity).mapNotNull { id ->
            fuelStore.preferred(id)?.let { FuelSource(id.ecu, it) }
        }.maxByOrNull { it.method.priority }
        var fuelSelection = AutomaticFuelSelection(engine, preferred)
        var lastSavedSource: FuelSource? = null
        repository.update { it.copy(fuelConnectionIdentity = engineIdentity,
            confirmedFuelEngine = engine, fuelSelectionStatus = if (engine == null)
                "Validando caudal directo. Estimaciones bloqueadas: falta confirmar motor de gasolina y cilindrada."
                else "Motor ${engine.displacementCc} cm³ gasolina · validando fuentes compatibles") }
        var savedCapabilities = emptyMap<String, Pair<Set<String>, Set<String>>>()
        suspend fun read(command: String): String {
            val response = requestStandard(link, command)
            val update = liveEcus.consume(command, response, SystemClock.elapsedRealtime())
            repository.update { it.copy(ecuInventory = update.inventory, readingSources =
                update.selectedSources.filterKeys { key -> key != "fuel" } + it.readingSources.filterKeys { key -> key == "fuel" }) }
            if (engineIdentity == null) update.selectedSources["rpm"]?.takeIf { it in calibrations }?.let { ecu ->
                repository.update { it.copy(fuelConnectionIdentity = identity(ecu)) }
            }
            val capabilities = update.inventory.associate { it.ecu to (it.supportedCommands to it.observedCommands) }
            if (capabilities != savedCapabilities) {
                repository.store.saveEcuInventory(update.inventory)
                savedCapabilities = capabilities
            }
            update.readings.filter { it.key != "fuel" }.forEach { acceptReading(it, "ecu:${update.selectedSources.getValue(it.key)}") }
            val fuelKey = mapOf("015E" to "fuel", "0110" to "maf", "010C" to "rpm", "010B" to "boost", "010F" to "intake")[command]
            if (fuelKey != null) {
                val affected = setOfNotNull(engineIdentity?.ecu, fuelSelection.active?.ecu)
                for (ecu in affected) {
                    if (StandardObdProtocol.decodeAll(command, response, SystemClock.elapsedRealtime(), ecu).none { it.key == fuelKey }) {
                        if (fuelSelection.unavailable(ecu, fuelKey)) {
                            tripRecording?.breakFuelInterval()
                            repository.update { it.copy(fuelSelectionStatus = "Fuente de consumo sin datos válidos · comprobando alternativas") }
                        }
                    }
                }
            }
            for (ecu in StandardObdProtocol.respondingEcus(command, response).sorted()) {
                for (sample in StandardObdProtocol.decodeAll(command, response, SystemClock.elapsedRealtime(), ecu)) {
                    if (sample.key != "fuel" && ecu != engineIdentity?.ecu) continue
                    val result = fuelSelection.add(ecu, sample)
                    val rate = result.reading ?: continue
                    val source = checkNotNull(result.source)
                    if (result.changed) {
                        tripRecording?.breakFuelInterval()
                        val configuration = fuelStore.save(identity(source.ecu), source.method)
                        repository.store.event("fuel_source_changed", org.json.JSONObject(configuration)
                            .put("elapsed_ms", rate.elapsedMs).put("previous", lastSavedSource?.toString()).toString())
                        lastSavedSource = source
                    }
                    repository.update { it.copy(fuelSelectionStatus = "${source.method.label} · ECU ${source.ecu} · validación operativa correcta",
                        readingSources = it.readingSources + ("fuel" to "${source.ecu}:${source.method.name}")) }
                    acceptReading(rate, "fuel:${source.ecu}:${source.method.name}")
                }
            }
            return response
        }
        val supported = mutableSetOf<Int>()
        val waitingSince = SystemClock.elapsedRealtime()
        while (currentCoroutineContext().isActive) {
            if (scanRequested) scanFaults(link, vehicle)
            val response = read("0100")
            if (StandardObdProtocol.hasData("0100", response)) {
                engineAvailable = true
                supported += StandardObdProtocol.supportedPids("0100", response)
                break
            }
            if (idleLinkShouldRest())
                throw VehicleStandby("La ECU no responde todavía. El adaptador descansa hasta la próxima comprobación.")
            connection(ConnectionPhase.ENGINE_REJECTED, "VIN verificado. El vehículo responde, pero todavía no entrega datos de motor compatibles. No se puede deducir si está apagado.")
            if (idleLinkShouldRest() && SystemClock.elapsedRealtime() - waitingSince > 30_000) {
                connection(ConnectionPhase.ENGINE_REJECTED, "Vehículo identificado por VIN. Sin datos compatibles de motor tras comprobar sus capacidades; puedes consultar su ficha y reintentar.")
                stopSelf()
                return
            }
            delay(2500)
        }
        for (page in (0..0xC0 step 0x20)) {
            if (page == 0) continue
            if (page != 0 && page !in supported) break
            val command = "01%02X".format(java.util.Locale.ROOT, page)
            supported += StandardObdProtocol.supportedPids(command, read(command))
        }
        val commands = StandardObdProtocol.supportedLiveCommands(supported)
        preferred = liveEcus.snapshot().inventory.map { identity(it.ecu) }.mapNotNull { id ->
            fuelStore.preferred(id)?.let { FuelSource(id.ecu, it) }
        }.maxByOrNull { it.method.priority } ?: preferred
        fuelSelection = AutomaticFuelSelection(engine, preferred)
        val polling = FuelPollingPlan(commands, preferred?.method ?: if (engine != null) FuelMethod.MAP else null)
        repository.store.event("obd_supported", "PIDs=$supported polling=$commands")
        connection(ConnectionPhase.READY, if (commands.isEmpty()) "La ECU responde, pero no anuncia señales de viaje compatibles. Puedes leer averías."
            else "Motor disponible. Se actualizan ${commands.size} señales compatibles.")
        val start = SystemClock.elapsedRealtime()
        var checkedAt = start
        var nextAdapterVoltageMs = start
        var initialFaultRead = true
        var firstLiveCycle = true
        while (currentCoroutineContext().isActive) {
            check(VehicleConnection.matches(vehicle, repository.activeVehicle)) { "La identidad o el protocolo del vehículo han cambiado; vuelve a conectar" }
            if (scanRequested || !firstLiveCycle && initialFaultRead && repository.beginOperation(AppOperation.SCAN_FAULTS)) {
                initialFaultRead = false
                scanFaults(link, vehicle)
                fuelSelection = AutomaticFuelSelection(engine, lastSavedSource ?: preferred)
                check(StandardObdProtocol.hasData("0100", requestStandard(link, "0100"))) { "El motor no confirma datos después de la lectura de averías" }
                connection(ConnectionPhase.READY, "Lectura terminada. Los datos del motor continúan actualizándose.")
            }
            if (SystemClock.elapsedRealtime() - checkedAt >= 60_000) {
                verifyIdentity(link, vehicle, initialVins)
                checkedAt = SystemClock.elapsedRealtime()
            }
            var hasEcuVoltage = false
            for (command in polling.due(SystemClock.elapsedRealtime())) {
                read(command)
                if (command == "0142") hasEcuVoltage = repository.state.value.readings["battery"]?.let {
                    SystemClock.elapsedRealtime() - it.elapsedMs in 0..15_000
                } == true
                delay(35)
            }
            if (!hasEcuVoltage && SystemClock.elapsedRealtime() >= nextAdapterVoltageMs) {
                val response = link.request("ATRV")
                val receivedAt = SystemClock.elapsedRealtime()
                StandardObdProtocol.decodeAdapterVoltage(response, receivedAt)?.let { acceptReading(it, "adapter") }
                nextAdapterVoltageMs = receivedAt + 30_000
            }
            firstLiveCycle = false
            if (commands.isEmpty()) delay(1000)
            if (idleLinkShouldRest() && SystemClock.elapsedRealtime() - start > 60_000) {
                connection(ConnectionPhase.WAITING_START, "Sin viaje detectado. El adaptador puede descansar hasta el siguiente intento.")
                return
            }
        }
    }

    private fun acceptReading(reading: Reading, source: String = "ecu") {
        if (repository.state.value.demo || !repository.state.value.identityConfirmed) return
        repository.update { it.copy(readings = it.readings + (reading.key to reading)) }
        (application as com.ingenierosweb.jumper.JumperApplication).remote.gateway.pump(
            repository.remoteSessionToken(), remoteParameterReadings(), SystemClock.elapsedRealtime())
        rateSamples++
        val now = SystemClock.elapsedRealtime()
        if (reading.key in setOf("rpm", "speed") && reading.value.isFinite() && reading.value >= 0 &&
            reading.elapsedMs <= now && now - reading.elapsedMs < 10_000) {
            lastVehicleReadingMs = maxOf(lastVehicleReadingMs, reading.elapsedMs)
            observationLease.realReading(reading.elapsedMs)
        }
        if (rateStartedMs == 0L) rateStartedMs = now
        if (now - rateStartedMs >= 5000) {
            val rate = rateSamples * 1000.0 / (now - rateStartedMs)
            repository.update { it.copy(telemetryRateHz = rate) }
            rateStartedMs = now; rateSamples = 0
        }
        if (!repository.state.value.demo && reading.key == "odometer") repository.recordVehicleOdometer(reading)
        repository.observeParkedFuel(reading)
        if (automatic && !repository.state.value.recording && !autoPrompted) {
            val values = repository.state.value.readings
            fun fresh(key: String) = values[key]?.takeIf { it.elapsedMs <= now && now - it.elapsedMs < 10_000 }?.value
            val rpm = fresh("rpm")
            val speed = fresh("speed")
            repository.update { it.copy(autoRecordingStatus = when {
                rpm == null -> "Esperando RPM recientes del motor"
                rpm <= 400 -> "Esperando motor en marcha"
                speed == null -> "Motor en marcha; esperando velocidad ECU fiable"
                speed < 3 -> "Motor en marcha; el viaje empezará cuando circules"
                else -> "Confirmando motor y movimiento para iniciar el viaje"
            }) }
        }
        if (automatic && !repository.state.value.monitoringPaused && !repository.state.value.recording && autoTripDetector.recordReading(reading, now)) {
            val locationReady = granted(Manifest.permission.ACCESS_FINE_LOCATION) && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
            if (locationReady && (foregroundMonitoring || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION))) {
                runCatching { beginTrip(automatically = true) }.onFailure {
                    if (!autoPrompted) { autoPrompted = true; repository.error("No se pudo iniciar el viaje automático", it) }
                }
            } else if (!autoPrompted) {
                autoPrompted = true
                val issue = if (!locationReady) "Motor y movimiento detectados. Concede ubicación precisa y activa GPS para grabar."
                    else "Motor y movimiento detectados. Falta ubicación «Permitir siempre» para iniciar sin abrir la app."
                repository.update { it.copy(message = issue, autoRecordingStatus = issue) }
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification("Viaje detectado · toca para iniciar"))
            }
        }
        if (tripDisconnection != null) return
        repository.store.reading(reading, source)
        if (!repository.state.value.recording) return
        val recording = tripRecording ?: return
        val change = recording.recordReading(reading, SystemClock.elapsedRealtime())
        change.derivedReadings.forEach { repository.store.reading(it, "calculated_injection") }
        change.fuelSplit?.let { prefix ->
            repository.store.event("consumption_segment_fuel_split", "cut_elapsed_ms=${change.cutElapsedMs}, pre_cut_liters=${prefix.liters}, pre_cut_seconds=${prefix.coveredSeconds}")
        }
        publishRecording()
        repository.update { state -> state.copy(samples = state.samples + 1 + change.derivedReadings.size,
            fuelHistory = if (reading.key == "fuel") (state.fuelHistory + reading.value.toFloat()).takeLast(90) else state.fuelHistory) }
    }
    /** A semantic ECU fuel-rate query must not silently return the automatic MAP/MAF estimate. */
    private fun remoteParameterReadings(): Map<String, Reading> = repository.state.value.let { state ->
        if (state.activeVehicle?.profile == VehicleProfile.JUMPER_DCU102 || state.readingSources["fuel"]?.endsWith(":DIRECT") == true)
            state.readings else state.readings - "fuel"
    }
    @SuppressLint("MissingPermission")
    private fun beginTrip(automatically: Boolean = false) {
        check(!repository.state.value.recording)
        uploadHandedOff = false
        check(repository.state.value.identityConfirmed) { "Confirma la identidad del vehículo antes de grabar" }
        check(granted(Manifest.permission.ACCESS_FINE_LOCATION)) { "Concede ubicación precisa para registrar el viaje" }
        check(locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) { "Activa la ubicación GPS del móvil" }
        promote(true, "Grabando viaje · GPS y OpenDiag")
        val session = repository.store.start()
        startedMs = SystemClock.elapsedRealtime()
        phoneDataNotBeforeMs = startedMs
        recordingAutomatic = automatically
        tripDisconnection = null
        lastVehicleReadingMs = startedMs
        if (automatically) repository.store.event("auto_trip_start", "Motor y velocidad ECU repetida confirmados; inicio sin Play")
        // Automatic selection can change models. A legacy factor is not transferable between them.
        val factor = repository.state.value.calibration.factor.takeIf { repository.activeVehicle?.profile == VehicleProfile.JUMPER_DCU102 }
        tripRecording = TripRecording(session, startedMs, repository.state.value.tankSettings, factor)
        recordingIdentity = RecordingIdentity(session, checkNotNull(repository.activeVehicle).id)
        autoTripDetector = AutoTripDetector()
        lastTripPhase = null
        lastChartBucket = -1; rateStartedMs = 0; rateSamples = 0
        repository.update { it.copy(recording = true, demo = false, sessionId = session, durationSeconds = 0, samples = 0, liters = 0.0,
            distanceKm = 0.0, ecuDistance = DistanceSnapshot(), fuelCoveredSeconds = 0.0, route = emptyList(), fuelHistory = emptyList(),
            gpsSpeed = null, gpsAccuracy = null, gpsElapsedMs = 0, message = null,
            terrain = TerrainSnapshot(), tripSeries = emptyList(), selectedTrip = null,
            appliedFuelFactor = factor, injectionFuelLph = null, injectionLiters = 0.0, injectionCoveredSeconds = 0.0,
            consumptionSegment = null,
            satellitesUsed = null, satellitesVisible = null, pressureHpa = null, phoneBatteryPercent = null,
            autoRecordingStatus = if (automatically) "Viaje iniciado automáticamente" else "Viaje iniciado manualmente") }
        publishRecording()
        checkpointRecording()
        repository.endOperation(AppOperation.START_TRIP)
        Handler(Looper.getMainLooper()).post {
            val state = repository.state.value
            if (!scope.isActive || !state.recording || state.demo || state.sessionId != session) return@post
            runCatching {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, listener, Looper.getMainLooper())
                sensors.start()
            }
                .onFailure { repository.error("No se pudo activar el GPS", it) }
        }
        repository.refreshHistory()
    }
    private fun acceptLocation(location: Location) {
        if (!canRecordPhoneData()) return
        acceptGps(GpsRecord.from(location))
    }
    private fun canRecordPhoneData(): Boolean = repository.state.value.let { state ->
        tripDisconnection == null && recordingIdentity?.acceptsPhoneData(state.sessionId, state.activeVehicle?.id, state.recording, state.demo) == true
    }
    private fun acceptGps(record: GpsRecord) {
        if (record.elapsedMs < phoneDataNotBeforeMs || !canRecordPhoneData()) return
        repository.store.gps(record)
        val msl = record.altitudeMslM
        tripRecording?.recordGps(GpsSample(record.elapsedMs, record.latitude, record.longitude, record.accuracyM,
            record.speedKmh, record.speedAccuracyMs, msl ?: record.altitudeWgs84M,
            if (msl != null) record.mslAccuracyM else record.verticalAccuracyM, if (msl != null) "MSL" else "WGS84"), SystemClock.elapsedRealtime())
        publishRecording()
        repository.update {
            val route = if ((record.accuracyM ?: Double.POSITIVE_INFINITY) <= 30) {
                val previous = if (it.route.size >= 2000) it.route.filterIndexed { i, _ -> i % 2 == 0 } else it.route
                previous + RoutePoint(record.latitude, record.longitude)
            } else it.route
            it.copy(samples = it.samples + 1, route = route)
        }
    }
    private fun captureChartPoint() {
        val state = repository.state.value
        val bucket = state.durationSeconds / 5
        if (bucket == lastChartBucket) return
        lastChartBucket = bucket
        val now = SystemClock.elapsedRealtime()
        fun reading(key: String) = state.readings[key]?.takeIf { now - it.elapsedMs < 15_000 }?.value
        val gpsFresh = now - state.gpsElapsedMs < 10_000
        val changedReference = state.tripSeries.isNotEmpty() && state.terrain.altitudeReference != lastChartReference
        lastChartReference = state.terrain.altitudeReference
        val point = TripChartPoint(state.durationSeconds.toDouble(), if (gpsFresh) state.gpsSpeed else null,
            reading("speed"), reading("fuel"), reading("coolant"), if (gpsFresh && !changedReference) state.terrain.altitudeM else null)
        repository.update { it.copy(tripSeries = (it.tripSeries + point).takeLast(1800)) }
    }
    private fun publishRecording() {
        val snapshot = tripRecording?.snapshot ?: return
        if (lastTripPhase != snapshot.timing.phase) {
            lastTripPhase = snapshot.timing.phase
            repository.store.event("trip_phase", "phase=${snapshot.timing.phase} moving_s=${snapshot.timing.movingSeconds} idle_s=${snapshot.timing.idleSeconds} stopped_s=${snapshot.timing.stoppedSeconds} unknown_s=${snapshot.timing.unknownSeconds}")
        }
        repository.update { state -> state.copy(
            readings = state.readings + snapshot.readings,
            liters = snapshot.liters, fuelCoveredSeconds = snapshot.fuelCoveredSeconds,
            injectionFuelLph = snapshot.injectionFuelLph, injectionLiters = snapshot.injectionLiters,
            injectionCoveredSeconds = snapshot.injectionCoveredSeconds,
            terrain = snapshot.terrain, distanceKm = snapshot.terrain.distanceKm, ecuDistance = snapshot.ecuDistance,
            consumptionSegment = snapshot.consumptionSegment, tankLevel = snapshot.tankLevel,
            gpsSpeed = snapshot.gpsSpeed, gpsAccuracy = snapshot.gpsAccuracy?.toFloat(), gpsElapsedMs = snapshot.gpsElapsedMs,
            durationSeconds = snapshot.durationSeconds, tripTiming = snapshot.timing) }
    }
    private fun checkpointRecording() {
        lastCheckpointMs = SystemClock.elapsedRealtime()
        val snapshot = tripRecording?.snapshot ?: return
        repository.store.checkpoint(RecordingCheckpoint.from(repository.state.value, startedMs, recordingAutomatic, snapshot.consumptionBaseline, lastVehicleReadingMs, tripDisconnection))
    }
    private var lastChartReference = ""
    private fun finishTrip(interrupted: Boolean = false, reason: String? = null) {
        if (!repository.state.value.recording) return
        tripRecording?.tick(SystemClock.elapsedRealtime())
        publishRecording()
        val state = repository.state.value
        locationManager.removeUpdates(listener)
        sensors.stop()
        checkpointRecording()
        repository.store.stop(state.distanceKm, state.liters, state.durationSeconds, state.fuelCoveredSeconds, interrupted, reason,
            tripDisconnection?.wallTimeMs)
        tripRecording = null
        recordingIdentity = null
        recordingAutomatic = false
        tripDisconnection = null
        repository.update { it.copy(recording = false, message = if (interrupted) "Registro interrumpido guardado; no había datos recientes del vehículo." else "Viaje guardado en el móvil",
            autoRecordingStatus = if (it.monitoringPaused) "Observación pausada por ti" else "Esperando el siguiente motor y movimiento") }
        repository.refreshHistory()
        handoffVehicleSession()
    }
    @SuppressLint("MissingPermission")
    private fun recoverTrip(): Boolean {
        if (!repository.state.value.identityConfirmed) return false
        val allowReal = granted(Manifest.permission.ACCESS_FINE_LOCATION) && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        if (allowReal) promote(true, "Recuperando registro de viaje")
        val saved = repository.store.recover(allowReal = allowReal) ?: return false
        recordingAutomatic = saved.automatic
        recordingIdentity = RecordingIdentity(saved.id, checkNotNull(repository.activeVehicle).id)
        startedMs = saved.startedMs
        phoneDataNotBeforeMs = SystemClock.elapsedRealtime()
        lastVehicleReadingMs = saved.lastVehicleReadingMs ?: (saved.startedMs + saved.duration * 1000)
        val automaticFuel = repository.activeVehicle?.profile != VehicleProfile.JUMPER_DCU102
        val recoveredLiters = if (automaticFuel) saved.liters * (saved.appliedFuelFactor ?: 1.0) else saved.liters
        val recoveredFactor = if (automaticFuel) null else saved.appliedFuelFactor
        tripRecording = TripRecording(saved.id, startedMs, repository.state.value.tankSettings, recoveredFactor,
            TripRecordingSeed(recoveredLiters, saved.covered, saved.injectionLiters, saved.injectionCoveredSeconds, saved.terrain, saved.consumptionBaseline, saved.timing, saved.ecuDistance))
        tripDisconnection = saved.disconnection
        saved.disconnection?.let { tripRecording?.disconnect(it.elapsedMs) }
        tripRecording?.tick(SystemClock.elapsedRealtime())
        lastChartBucket = -1
        repository.update { it.copy(recording = true, demo = saved.demo, sessionId = saved.id, distanceKm = saved.distance,
            liters = recoveredLiters, fuelCoveredSeconds = saved.covered, durationSeconds = saved.duration, samples = saved.samples,
            terrain = saved.terrain, tripSeries = emptyList(),
            appliedFuelFactor = recoveredFactor, injectionLiters = saved.injectionLiters,
            injectionCoveredSeconds = saved.injectionCoveredSeconds, injectionFuelLph = null,
            message = "Registro recuperado. El intervalo sin datos queda marcado por las trazas.") }
        publishRecording()
        resumeConnectedTrip()
        // The five-minute deadline may have elapsed since the persisted checkpoint was read.
        if (!repository.state.value.recording || tripRecording == null) return false
        if (!saved.demo) {
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, listener, Looper.getMainLooper())
            sensors.start()
        }
        return true
    }
    private suspend fun checkEngineSession(link: BleElmTransport, maxAttempts: Int, readingFaults: Boolean = false): EngineSessionResult =
        AwaitEngineSession().execute(
            exchange = { link.request(it) },
            onWaiting = { attempt, answer ->
                repository.store.event("engine_session_wait", "Intento $attempt: " + answer.trim())
                if (!readingFaults) connection(ConnectionPhase.WAITING_ENGINE,
                    "Bluetooth conectado. Comprobando una respuesta válida del motor.", attempt)
            },
            keepWaiting = { !explicitlyStopped },
            wait = { attempt -> delay((1500L * attempt).coerceAtMost(4500)) },
            maxAttempts = maxAttempts,
        )

    private suspend fun awaitEngineSession(link: BleElmTransport): Boolean {
        engineAvailable = false
        connection(ConnectionPhase.CONFIGURING, "Comprobando la disponibilidad de datos del motor.")
        suspend fun readQueuedFaults() {
            if (!scanRequested) return
            val vehicle = checkNotNull(repository.activeVehicle)
            configureStandard(link, protocolFor(vehicle), reset = false)
            scanFaults(link, vehicle)
            configureManufacturer(link)
        }
        readQueuedFaults()
        do {
            val result = checkEngineSession(link, maxAttempts = 4)
            repository.store.event("engine_availability", org.json.JSONObject().put("status", result.status.name)
                .put("attempts", result.attempts).put("response", result.response).toString())
            if (result.ready) {
                engineAvailable = true
                connection(ConnectionPhase.READY, if (result.status == EngineSessionStatus.READ_ONLY)
                    "El motor responde a la lectura de datos. Detección de viaje disponible."
                    else "Comunicación con la ECU preparada. Consultando datos del motor.")
                return true
            }
            if (idleLinkShouldRest())
                throw VehicleStandby("El motor todavía no ofrece datos compatibles. El adaptador descansa antes de volver a comprobarlo.")
            val detail = if (result.status == EngineSessionStatus.REJECTED)
                "La ECU responde, pero rechaza la sesión y no confirma datos compatibles."
                else "No hay una respuesta válida del motor. Comprueba el contacto y el adaptador."
            if (!(automatic || repository.state.value.recording)) {
                connection(ConnectionPhase.ERROR, "$detail Puedes volver a conectar.")
                stopSelf()
                return false
            }
            // Observation has no scan operation open while the vehicle is parked.
            for (remaining in 30 downTo 1) {
                currentCoroutineContext().ensureActive()
                readQueuedFaults()
                connection(if (result.status == EngineSessionStatus.REJECTED) ConnectionPhase.ENGINE_REJECTED else ConnectionPhase.WAITING_ENGINE,
                    "$detail Nueva comprobación automática en $remaining s.", retry = remaining)
                delay(1000)
            }
        } while (currentCoroutineContext().isActive && (automatic || repository.state.value.recording))
        return false
    }
    private fun connection(phase: ConnectionPhase, detail: String? = null, attempt: Int = 0, retry: Int? = null) {
        repository.setConnection(ConnectionStatus(phase, detail, attempt, retry))
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION,
            notification(repository.state.value.connectionStatus.title)) }
    }
    private suspend fun waitBeforeReconnect(seconds: Int, attempt: Int, detail: String, resting: Boolean = false) {
        for (remaining in seconds.coerceAtLeast(1) downTo 1) {
            if (!canKeepObserving()) return
            connection(if (resting) ConnectionPhase.WAITING_START else ConnectionPhase.RECONNECTING, detail, attempt, remaining)
            delay(1000)
        }
    }
    private fun releaseServiceOperations() {
        listOf(AppOperation.START_TRIP, AppOperation.STOP_TRIP, AppOperation.SCAN_FAULTS,
            AppOperation.VEHICLE_SWITCH, AppOperation.VEHICLE_CONFIRM, AppOperation.VEHICLE_DISCOVERY).forEach(repository::endOperation)
        scanRequested = false
        repository.update { it.copy(faultsBusy = false) }
    }
    private fun idleLinkShouldRest(): Boolean = repository.state.value.let {
        ObservationPolicy.shouldReleaseIdleLink(it.interfaceVisible, it.recording, it.faultsBusy)
    }
    private fun canKeepObserving(): Boolean = repository.state.value.let {
        it.interfaceVisible || it.recording || it.faultsBusy || observationLease.open()
    }
    private suspend fun restUntilPresence() {
        automatic = false
        foregroundMonitoring = false
        startAfterIdentification = false
        connectionLoop.stop()
        transport?.close()
        clearResolvedProtocol()
        locationManager.removeUpdates(listener)
        sensors.stop()
        repository.markLinkClosed()
        connection(ConnectionPhase.DISCONNECTED, "En reposo. Android avisará cuando vuelva a aparecer el adaptador.")
        repository.store.event("observation_idle", "Sin vehículo: detenidos enlace, GPS y sensores; detección pasiva conservada")
        handoffVehicleSession()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    private fun handoffVehicleSession() {
        if (!hadRealVehicleSession || uploadHandedOff) return
        uploadHandedOff = true
        (application as JumperApplication).cloud.vehicleSessionEnded()
    }
    private fun resumeObservation() {
        observationLease.rearm()
        repository.pauseObservation(false)
        if (repository.state.value.autoStart) observeAdapter(this, repository)
    }
    private fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    private fun promote(location: Boolean, text: String) {
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            (if (location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        startForeground(NOTIFICATION, notification(text), type)
    }
    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, TripService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val brand = getString(R.string.app_name)
        val title = repository.activeVehicle?.name?.let { "$brand · $it" } ?: brand
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification_vehicle).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).addAction(0, "Detener", stop).build()
    }
    override fun onDestroy() {
        (application as com.ingenierosweb.jumper.JumperApplication).remote.serviceActive(false)
        runCatching {
            if (explicitlyStopped) finishTrip()
            else if (repository.state.value.recording) {
                markTripDisconnected()
                tripRecording?.tick(SystemClock.elapsedRealtime())
                publishRecording()
                checkpointRecording()
            }
        }
        automatic = false
        locationManager.removeUpdates(listener)
        sensors.stop()
        transport?.close(); scope.cancel(); dispatcher.close()
        repository.update { it.copy(recording = false, identityConfirmed = false, identification = null, vehicleSessionActive = false,
            readings = emptyMap(), gpsSpeed = null) }
        releaseServiceOperations()
        val phase = repository.state.value.connectionStatus.phase
        if (phase !in setOf(ConnectionPhase.ERROR, ConnectionPhase.WAITING_START, ConnectionPhase.DISCONNECTED))
            repository.setConnection(ConnectionStatus(ConnectionPhase.DISCONNECTED,
                if (repository.state.value.monitoringPaused) "Observación pausada. Pulsa Conectar para volver a intentarlo." else "Servicio finalizado. Tus registros se conservan."))
        repository.store.event("service_stop", "Servicio detenido")
        if (hadRealVehicleSession && !uploadHandedOff) (application as JumperApplication).cloud.sendNow()
        super.onDestroy()
    }
}
