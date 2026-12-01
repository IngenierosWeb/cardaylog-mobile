package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.os.SystemClock
import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.Duration
import java.time.Instant

class AppRepository(
    context: Context,
    var store: DiagnosticStore,
    private var refueling: Refueling,
    private var configureTank: ConfigureTank,
    tankSettings: TankSettings,
    private var parkedFuelObservation: ObserveParkedFuel,
    private var heaterLog: HeaterLog,
) {
    private val observationLease = ObservationLeaseStore(context)
    private var workspaceContext = context
    private var vehiclePreferences = context.getSharedPreferences("jumper", Context.MODE_PRIVATE)
    private var managementContext: Context? = null
    lateinit var vehicles: VehicleRegistry
        private set
    private var discoveringVehicle = false
    val activeVehicle: Vehicle? get() = if (::vehicles.isInitialized && !discoveringVehicle) vehicles.activeId?.let(vehicles::get) else null
    val preferences = context.getSharedPreferences("jumper", Context.MODE_PRIVATE)
    private val operationGate = OperationGate()
    private var parkedFuelAvailable = true
    private val savedVehicleOdometer = readStoredVehicleOdometer()
    private val mutable = MutableStateFlow(AppState(
        linkedAddress = readStoredAddress(),
        autoStart = preferences.getBoolean("auto_start", false),
        monitoringPaused = preferences.getBoolean("monitoring_paused", false),
        history = store.history(),
        vehicleOdometerKm = savedVehicleOdometer?.first,
        vehicleOdometerUtc = savedVehicleOdometer?.second,
        parkedFuel = parkedFuelObservation.snapshot,
        tankSettings = tankSettings
    ))
    val state = mutable.asStateFlow()
    init { refreshRefuels(); refreshHeaterLog() }
    fun update(block: (AppState) -> AppState) = mutable.update(block)
    @Synchronized fun beginOperation(operation: AppOperation): Boolean {
        if (!operationGate.tryBegin(operation)) return false
        update { it.copy(operations = operationGate.busy) }
        return true
    }
    @Synchronized fun endOperation(operation: AppOperation) {
        operationGate.finish(operation)
        update { it.copy(operations = operationGate.busy) }
    }
    fun feedback(message: String) {
        runCatching { store.event("ui_feedback", message) }
        update { it.copy(message = message, messageRevision = it.messageRevision + 1) }
    }
    fun setConnection(status: ConnectionStatus) {
        val previousPhase = state.value.connectionStatus.phase
        update { current ->
            val since = status.sinceElapsedMs.takeIf { it > 0 } ?: if (current.connectionStatus.phase == status.phase)
                current.connectionStatus.sinceElapsedMs else SystemClock.elapsedRealtime()
            current.copy(connectionStatus = status.copy(sinceElapsedMs = since), connection = status.title)
        }
        if (previousPhase != status.phase) runCatching { store.event("connection_phase", "${status.phase}: ${status.detail.orEmpty()}") }
    }
    fun pauseObservation(paused: Boolean) {
        preferences.edit().putBoolean("monitoring_paused", paused).apply()
        update { it.copy(monitoringPaused = paused) }
    }
    private var visibleInterfaces = 0
    @Synchronized fun interfaceStarted() {
        if (visibleInterfaces == 0) observationLease.rearm()
        visibleInterfaces++
        update { it.copy(interfaceVisible = true) }
    }
    @Synchronized fun interfaceStopped() {
        visibleInterfaces = (visibleInterfaces - 1).coerceAtLeast(0)
        update { it.copy(interfaceVisible = visibleInterfaces > 0) }
    }
    @Synchronized fun diagnosticSnapshot(): Pair<DiagnosticStore, AppState> = store to state.value
    @Synchronized fun <T> inVehicleContext(vehicleId: String?, expectedStore: DiagnosticStore, block: () -> T): T {
        check(activeVehicle?.id == vehicleId && store === expectedStore) { "El vehículo ha cambiado. Repite la operación en el vehículo seleccionado." }
        return block()
    }
    private fun readStoredAddress(): String? {
        val saved = preferences.getString("adapter", null) ?: return null
        val normalized = normalizeBluetoothAddress(saved)
        if (normalized != saved) {
            preferences.edit().putString("adapter", normalized).apply()
            store.event("association_migrated", "Dirección del adaptador guardado normalizada para Android")
        }
        return normalized
    }
    @Synchronized fun link(address: String) {
        val normalized = normalizeBluetoothAddress(address)
        if (state.value.linkedAddress != normalized) markLinkClosed()
        preferences.edit().putString("adapter", normalized).apply()
        update { it.copy(linkedAddress = normalized, message = "OpenDiag vinculado",
            identityConfirmed = it.identityConfirmed && it.linkedAddress == normalized,
            vehicleSessionActive = it.vehicleSessionActive && it.linkedAddress == normalized,
            adapterFirmware = it.adapterFirmware.takeIf { _ -> it.linkedAddress == normalized },
            adapterFirmwareReadUtc = it.adapterFirmwareReadUtc.takeIf { _ -> it.linkedAddress == normalized },
            presenceRegistration = it.presenceRegistration?.takeIf { registration -> registration.address.equals(normalized, true) }) }
        store.event("association", "Adaptador vinculado")
    }
    fun autoStart(enabled: Boolean) {
        preferences.edit().putBoolean("auto_start", enabled).apply()
        update { it.copy(autoStart = enabled) }
    }
    fun error(message: String, throwable: Throwable? = null) {
        store.event("error", message, throwable)
        update { it.copy(message = message, messageRevision = it.messageRevision + 1, errorCount = it.errorCount + 1) }
    }
    fun refreshHistory() = update { it.copy(history = store.history()) }
    private fun refreshRefuels() {
        runCatching { refueling.load() }.onSuccess { result ->
            update { it.copy(refuels = result.entries, calibration = result.calibration) }
        }.onFailure {
            store.event("refuels_read_failed", "Se conserva el diario original; no se puede calibrar", it)
            update { state -> state.copy(calibration = CalibrationStatus(message = "No se pudo leer el diario de repostajes. Exporta el diagnóstico.")) }
        }
    }
    private fun refreshHeaterLog() {
        runCatching { heaterLog.load() }.onSuccess { result ->
            update { it.copy(heaterEntries = result.entries, heaterSummary = result.summary, heaterMessage = null) }
        }.onFailure {
            store.event("heater_log_read_failed", "Se conserva el diario original de calefacción", it)
            update { state -> state.copy(heaterMessage = "No se pudo leer el registro de calefacción. Exporta el diagnóstico.") }
        }
    }
    @Synchronized fun saveHeaterUsage(draft: HeaterUsageDraft, id: String? = null) {
        requireSelectedVehicle()
        state.value.activeVehicle?.let { vehicle ->
            check(!draft.useParkedDrop || vehicle.heaterFuelSupply == HeaterFuelSupply.MAIN_TANK) {
                "Confirma que la calefacción usa el depósito principal antes de asignarle una bajada de ese depósito"
            }
        }
        check(!::vehicles.isInitialized || activeVehicle?.heaterPresent == true) { "Activa la calefacción auxiliar en la ficha de este vehículo antes de registrar su uso" }
        requireVehicle()
        val current = state.value
        check(!(current.demo && current.recording)) { "Finaliza la demostración para guardar un uso real de calefacción" }
        val existing = id?.let { selected -> current.heaterEntries.firstOrNull { it.id == selected }
            ?: throw IllegalArgumentException("El registro de calefacción ya no existe") }
        val tripId = if (existing != null) existing.tripId else current.sessionId.takeIf { current.recording && !current.demo }
        val drop = current.parkedFuel.lastChange.takeIf { current.tankSettings.sensorTrusted }
        val result = heaterLog.save(draft, id, tripId, drop, Instant.now().toString())
        store.event("heater_usage_saved", "id=${result.entries.last().id}, origen=${result.entries.last().source}")
        update { it.copy(heaterEntries = result.entries, heaterSummary = result.summary, heaterMessage = null,
            message = "Uso de calefacción guardado") }
    }
    @Synchronized fun removeHeaterUsage(id: String) {
        requireVehicle()
        check(!(state.value.demo && state.value.recording)) { "Finaliza la demostración antes de modificar registros reales" }
        val result = heaterLog.remove(id)
        store.event("heater_usage_removed", "Registro de calefacción eliminado por el usuario")
        update { it.copy(heaterEntries = result.entries, heaterSummary = result.summary, heaterMessage = null,
            message = "Registro de calefacción eliminado") }
    }
    @Synchronized fun observeParkedFuel(reading: Reading) {
        val current = state.value
        if (current.demo || !parkedFuelAvailable) return
        runCatching {
            parkedFuelObservation.recordReading(reading, current.readings["odometer"], current.readings["speed"],
                Instant.now().toString(), SystemClock.elapsedRealtime())
        }.onSuccess { snapshot -> update { it.copy(parkedFuel = snapshot) } }
            .onFailure {
                parkedFuelAvailable = false
                store.event("parked_fuel_unavailable", "Se conserva el registro; no se pueden actualizar comparaciones en parado", it)
                update { state -> state.copy(parkedFuel = state.parkedFuel.copy(status = "No se puede actualizar la comparación. Exporta el diagnóstico.")) }
            }
    }
    private fun resetParkedFuel(settings: TankSettings? = null) {
        if (!parkedFuelAvailable) return
        runCatching { if (settings != null) parkedFuelObservation.configure(settings) else parkedFuelObservation.afterRefuel() }
            .onSuccess { snapshot -> update { it.copy(parkedFuel = snapshot) } }
            .onFailure { parkedFuelAvailable = false; store.event("parked_fuel_reset_failed", "No se puede establecer otra referencia del depósito", it) }
    }
    fun recordVehicleOdometer(reading: Reading) {
        if (state.value.demo || reading.key != "odometer" || reading.unit != "km" || !reading.value.isFinite() || reading.value < 0) return
        val utc = Instant.now().toString()
        vehiclePreferences.edit().putString("last_real_odometer_km", reading.value.toString()).putString("last_real_odometer_utc", utc).apply()
        update { it.copy(vehicleOdometerKm = reading.value, vehicleOdometerUtc = utc) }
    }
    private fun readStoredVehicleOdometer(): Pair<Double, String>? {
        val km = vehiclePreferences.getString("last_real_odometer_km", null)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
        val utc = vehiclePreferences.getString("last_real_odometer_utc", null) ?: return null
        if (runCatching { Instant.parse(utc) }.isFailure) return null
        return km to utc
    }
    @Synchronized fun addRefuel(odometerKm: Double, liters: Double, full: Boolean, pricePerLiterEur: Double? = null,
        useVehicleOdometer: Boolean = false) {
        requireSelectedVehicle()
        requireVehicle()
        val current = state.value
        val readingUtc = if (useVehicleOdometer) {
            check(current.vehicleOdometerKm == odometerKm) { "La lectura del odómetro ha cambiado. Compruébala o introdúcela a mano." }
            val utc = checkNotNull(current.vehicleOdometerUtc) { "No hay una lectura de odómetro guardada" }
            val age = Duration.between(Instant.parse(utc), Instant.now()).seconds
            check(age in 0L..600L) { "La lectura del odómetro tiene más de 10 minutos. Compruébala e introdúcela a mano." }
            utc
        } else null
        val result = refueling.add(odometerKm, liters, full, current.recording, pricePerLiterEur,
            if (useVehicleOdometer) "ecu" else "manual", readingUtc,
            stationary = RefuelEligibility.stationary(current, SystemClock.elapsedRealtime()))
        resetParkedFuel()
        store.event("refuel_added", "Repostaje guardado; depósito lleno=$full")
        update { it.copy(refuels = result.entries, calibration = result.calibration, message = "Repostaje guardado") }
    }
    fun removeLastRefuel() {
        requireVehicle()
        val result = refueling.removeLast(state.value.recording)
        store.event("refuel_removed", "Último repostaje eliminado por el usuario")
        update { it.copy(refuels = result.entries, calibration = result.calibration, message = "Último repostaje eliminado") }
    }
    @Synchronized fun configureTank(capacityLiters: Double, sensorTrusted: Boolean) {
        requireSelectedVehicle()
        requireVehicle()
        val settings = configureTank.execute(capacityLiters, sensorTrusted, state.value.recording)
        resetParkedFuel(settings)
        store.saveArchiveMetadata()
        store.event("tank_settings", "capacidad=$capacityLiters, aforador_fiable=$sensorTrusted")
        update { it.copy(tankSettings = settings, tankLevel = TankLevelTracker(settings).snapshot, message = "Ajustes del depósito guardados") }
    }
    private fun requireVehicle() { check(managementContext == null || activeVehicle != null) { "Selecciona primero un vehículo" } }
    private fun requireSelectedVehicle() {
        check(!::vehicles.isInitialized || activeVehicle != null) { "Selecciona o añade un vehículo en Garaje antes de guardar sus datos" }
    }
    @Synchronized fun saveVehicle(draft: VehicleDraft, id: String? = null): Vehicle {
        val existing = id?.let { requireNotNull(vehicles.get(it)) { "Vehículo desconocido" } }
        val editingActive = existing != null && existing.id == activeVehicle?.id
        val current = state.value
        val technicalChanged = existing != null && (existing.profile != draft.profile || existing.protocol != draft.protocol)
        check(!editingActive || !technicalChanged || (!current.vehicleSessionActive && !current.identityConfirmed &&
            current.identification == null && !current.recording)) {
            "Desconecta y finaliza el viaje antes de cambiar el perfil o el protocolo"
        }
        require(draft.year.isBlank() || draft.year.trim().matches(Regex("[0-9]{4}"))) { "Indica un año de cuatro cifras o déjalo vacío" }
        val saved = vehicles.save(Vehicle(existing?.id ?: java.util.UUID.randomUUID().toString(), draft.name,
            existing?.vin, draft.make.trim(), draft.model.trim(), draft.year.trim(), draft.owned, draft.profile, draft.protocol, draft.heaterPresent,
            draft.heaterPresence, draft.victronPresence, draft.heaterFuelSupply))
        if (editingActive) {
            store.setVehicleDescriptor(saved)
            if (existing?.auxiliaryFuelConsumerPresent != saved.auxiliaryFuelConsumerPresent || existing?.heaterFuelSupply != saved.heaterFuelSupply) {
                refueling = Refueling(RefuelStore(workspaceContext, saved.auxiliaryFuelConsumerPresent, saved.heaterFuelSupply), store, saved.auxiliaryFuelConsumerPresent, saved.heaterFuelSupply)
                refreshRefuels()
            }
        }
        update { it.copy(vehicles = vehicles.all(), activeVehicle = activeVehicle) }
        if (activeVehicle == null && !current.vehicleSessionActive && !current.identityConfirmed &&
            current.identification == null && !current.recording) activateVehicle(saved.id)
        return saved
    }
    @Synchronized fun createVehicle(draft: VehicleDraft, vin: String? = null): Vehicle {
        val valid = vin?.let { requireNotNull(VinIdentity.normalize(it)) { "VIN no válido" } }
        require(valid == null || vehicles.findByVin(valid) == null) { "El VIN ya pertenece a otro vehículo" }
        val saved = vehicles.save(Vehicle(java.util.UUID.randomUUID().toString(), draft.name, valid,
            draft.make, draft.model, draft.year, draft.owned, draft.profile, draft.protocol, draft.heaterPresent,
            draft.heaterPresence, draft.victronPresence, draft.heaterFuelSupply))
        update { it.copy(vehicles = vehicles.all()) }; return saved
    }
    @Synchronized fun activateVehicle(id: String) {
        check(!state.value.recording) { "Finaliza el viaje antes de cambiar de vehículo" }
        val selected = requireNotNull(vehicles.get(id)) { "Vehículo desconocido" }
        discoveringVehicle = false
        val context = vehicles.storageContext(id)
        val settings = TankSettingsPersistence(context)
        val diagnostic = DiagnosticStore(context, settings)
        diagnostic.setVehicleDescriptor(selected)
        vehicles.activate(id)
        workspaceContext = context; vehiclePreferences = context.getSharedPreferences("jumper", Context.MODE_PRIVATE)
        store = diagnostic
        refueling = Refueling(RefuelStore(context, selected.auxiliaryFuelConsumerPresent, selected.heaterFuelSupply), diagnostic, selected.auxiliaryFuelConsumerPresent, selected.heaterFuelSupply)
        configureTank = ConfigureTank(settings)
        parkedFuelObservation = ObserveParkedFuel(ParkedFuelPersistence(context, diagnostic), settings.load())
        heaterLog = HeaterLog(HeaterStore(context)); parkedFuelAvailable = true
        val odometer = readStoredVehicleOdometer()
        val old = state.value
        mutable.value = AppState(linkedAddress = old.linkedAddress, autoStart = old.autoStart,
            interfaceVisible = visibleInterfaces > 0, presenceRegistration = old.presenceRegistration,
            adapterFirmware = old.adapterFirmware, adapterFirmwareReadUtc = old.adapterFirmwareReadUtc,
            monitoringPaused = old.monitoringPaused, observingAutomatically = old.observingAutomatically, operations = operationGate.busy,
            connectionStatus = old.connectionStatus, connection = old.connection,
            vehicles = vehicles.all(), activeVehicle = selected, history = diagnostic.history(),
            vehicleOdometerKm = odometer?.first, vehicleOdometerUtc = odometer?.second,
            parkedFuel = parkedFuelObservation.snapshot, tankSettings = settings.load(), faultReport = diagnostic.loadFaultReport(),
            ecuIdentification = diagnostic.loadEcuIdentification(),
            ecuInventory = diagnostic.loadEcuInventory(),
            moduleHistoryReport = diagnostic.loadModuleHistoryReport(),
            lastConnectionProtocol = preferredConnectionProtocol(selected),
            lastConnectionDialect = vehiclePreferences.getString("last_connection_dialect", null),
            lastConnectionUtc = vehiclePreferences.getString("last_connection_utc", null))
        refreshRefuels(); refreshHeaterLog()
    }

    /** Browsing never changes the registry selection or the writer used by the live session. */
    private fun garageJournal(id: String): AppRepository {
        val vehicle = requireNotNull(vehicles.get(id)) { "Vehículo desconocido" }
        val context = vehicles.storageContext(id)
        val settings = TankSettingsPersistence(context)
        val diagnostic = DiagnosticStore(context, settings)
        diagnostic.setVehicleDescriptor(vehicle)
        val snapshot = AppRepository(context, diagnostic,
            Refueling(RefuelStore(context, vehicle.auxiliaryFuelConsumerPresent, vehicle.heaterFuelSupply), diagnostic, vehicle.auxiliaryFuelConsumerPresent, vehicle.heaterFuelSupply),
            ConfigureTank(settings), settings.load(),
            ObserveParkedFuel(ParkedFuelPersistence(context, diagnostic), settings.load()),
            HeaterLog(HeaterStore(context)))
        val prefs = context.getSharedPreferences("jumper", Context.MODE_PRIVATE)
        snapshot.update { it.copy(activeVehicle = vehicle, vehicles = vehicles.all(),
            ecuInventory = diagnostic.loadEcuInventory(),
            moduleHistoryReport = diagnostic.loadModuleHistoryReport(),
            ecuIdentification = diagnostic.loadEcuIdentification(), faultReport = diagnostic.loadFaultReport(),
            lastConnectionProtocol = preferredConnectionProtocol(vehicle),
            lastConnectionDialect = prefs.getString("last_connection_dialect", null),
            lastConnectionUtc = prefs.getString("last_connection_utc", null)) }
        return snapshot
    }

    fun garageSnapshot(id: String): AppState = garageJournal(id).state.value

    fun preferredConnectionProtocol(vehicle: Vehicle): ObdProtocol? {
        val prefs = vehicles.storageContext(vehicle.id).getSharedPreferences("jumper", Context.MODE_PRIVATE)
        return prefs.getString("last_connection_protocol", null)?.let { name ->
            ObdProtocol.entries.firstOrNull { it.name == name && it != ObdProtocol.AUTO }
        } ?: vehicle.protocol.takeIf { it != ObdProtocol.AUTO }
    }

    fun automaticFuelStore(): AutomaticFuelStore = AutomaticFuelStore(workspaceContext)

    @Synchronized fun confirmPetrolEngine(displacementCc: Int?) {
        check(!state.value.recording) { "Detén el viaje antes de cambiar los datos del motor" }
        check(state.value.identityConfirmed) { "Conecta el vehículo antes de confirmar el motor" }
        val identity = requireNotNull(state.value.fuelConnectionIdentity) { "Falta una identificación ECU actual" }
        val engine = displacementCc?.let { ConfirmedPetrolEngine(it, "Ficha técnica P.1/P.3 confirmada por el usuario") }
        automaticFuelStore().confirmEngine(identity, engine)
        store.event("fuel_engine_confirmation", "ECU=${identity.ecu}; CALID=${identity.calibration}; cc=${engine?.displacementCc}; evidence=${engine?.evidence}")
        update { it.copy(confirmedFuelEngine = engine, fuelSelectionStatus = "Datos guardados. Reconecta para validar los métodos compatibles.") }
    }

    @Synchronized fun rememberConnection(protocol: ObdProtocol, dialect: String) {
        check(state.value.identityConfirmed && activeVehicle != null)
        val utc = Instant.now().toString()
        vehiclePreferences.edit().putString("last_connection_protocol", protocol.name)
            .putString("last_connection_dialect", dialect).putString("last_connection_utc", utc).apply()
        update { it.copy(lastConnectionProtocol = protocol, lastConnectionDialect = dialect, lastConnectionUtc = utc) }
    }

    @Synchronized fun saveGarageHeater(id: String, draft: HeaterUsageDraft, entryId: String? = null) {
        val vehicle = requireNotNull(vehicles.get(id))
        check(vehicle.heaterPresent) { "Confirma la calefacción en Equipamiento antes de registrar su uso" }
        if (id == activeVehicle?.id) {
            saveHeaterUsage(draft, entryId)
            return
        }
        check(!draft.useParkedDrop || vehicle.heaterFuelSupply == HeaterFuelSupply.MAIN_TANK) {
            "Confirma que la calefacción usa el depósito principal antes de asignarle una bajada de ese depósito"
        }
        val context = vehicles.storageContext(id)
        val diagnostics = DiagnosticStore(context)
        val journal = HeaterLog(HeaterStore(context))
        val existing = entryId?.let { selected -> journal.load().entries.firstOrNull { it.id == selected }
            ?: throw IllegalArgumentException("El registro de calefacción ya no existe") }
        val settings = TankSettingsPersistence(context).load()
        val drop = if (settings.sensorTrusted && draft.useParkedDrop)
            ParkedFuelPersistence(context, diagnostics).load()?.lastChange else null
        val result = journal.save(draft, entryId, existing?.tripId, drop, Instant.now().toString())
        diagnostics.event("heater_usage_saved", "id=${result.entries.last().id}, origen=${result.entries.last().source}")
    }

    @Synchronized fun removeGarageHeater(id: String, entryId: String) {
        requireNotNull(vehicles.get(id))
        if (id == activeVehicle?.id) {
            removeHeaterUsage(entryId)
            return
        }
        val context = vehicles.storageContext(id)
        HeaterLog(HeaterStore(context)).remove(entryId)
        DiagnosticStore(context).event("heater_usage_removed", "Registro de calefacción eliminado por el usuario")
    }

    @Synchronized fun beginVehicleDiscovery() {
        if (discoveringVehicle) return
        check(!state.value.recording) { "Finaliza el viaje antes de conectar otro vehículo" }
        markLinkClosed()
        discoveringVehicle = true
        val context = VehicleStorageContext(requireNotNull(managementContext), "pending-${java.util.UUID.randomUUID()}")
        workspaceContext = context
        vehiclePreferences = context.getSharedPreferences("jumper", Context.MODE_PRIVATE)
        val settings = TankSettingsPersistence(context)
        store = DiagnosticStore(context, settings)
        refueling = Refueling(RefuelStore(context), store)
        configureTank = ConfigureTank(settings)
        heaterLog = HeaterLog(HeaterStore(context))
        parkedFuelObservation = ObserveParkedFuel(ParkedFuelPersistence(context, store), settings.load())
        val old = state.value
        mutable.value = AppState(linkedAddress = old.linkedAddress, autoStart = old.autoStart,
            monitoringPaused = old.monitoringPaused, interfaceVisible = old.interfaceVisible,
            presenceRegistration = old.presenceRegistration, operations = operationGate.busy,
            vehicles = vehicles.all(), adapterFirmware = old.adapterFirmware,
            adapterFirmwareReadUtc = old.adapterFirmwareReadUtc,
            connectionStatus = ConnectionStatus(ConnectionPhase.CONNECTING,
                "Identificando otro vehículo. Esta sesión empieza sin datos anteriores."))
    }
    fun offerIdentification(value: VehicleIdentification) = update { it.copy(identification = value, identityConfirmed = false) }
    fun markIdentityConfirmed(value: Boolean) = update { it.copy(identityConfirmed = value, identification = if (value) null else it.identification) }
    private var linkGeneration = 0L
    private var liveLink = false
    @Synchronized fun remoteSessionToken(): RemoteSessionToken? {
        val current = state.value
        val vehicle = current.activeVehicle ?: return null
        val protocol = current.detectedProtocol ?: return null
        if (!liveLink || !current.identityConfirmed || current.demo) return null
        val vin = vehicle.vin ?: return null
        val fuel = current.fuelConnectionIdentity
        val observedEcus = current.readingSources.values.map { it.substringBefore(':') }
            .filter { it.matches(Regex("[A-F0-9]{2,8}|ELM")) }.distinct().sorted().joinToString(",").ifBlank { null }
        return RemoteSessionToken(linkGeneration, vehicle.id, vin, fuel?.ecu ?: observedEcus, protocol.name, fuel?.dialect)
    }
    @Synchronized fun beginLink(): Pair<Long, String?> {
        val address = state.value.linkedAddress
        return beginLink(address) to address
    }
    @Synchronized fun beginLink(address: String?): Long {
        check(address == state.value.linkedAddress) { "El adaptador ha cambiado; vuelve a conectar" }
        linkGeneration++
        liveLink = true
        update { it.copy(identityConfirmed = false, identification = null, vehicleSessionActive = true,
            detectedProtocol = null, protocolDetectionSource = null, readings = emptyMap(),
            ecuInventory = emptyList(), readingSources = emptyMap(),
            gpsSpeed = null, gpsAccuracy = null, gpsElapsedMs = 0, telemetryRateHz = 0.0,
            unsupportedSignals = emptySet(), lastTrace = "Preparando una nueva conexión") }
        return linkGeneration
    }
    @Synchronized fun markLinkClosed(generation: Long? = null): Boolean {
        if (generation != null && generation != linkGeneration) return false
        liveLink = false
        update { it.copy(identityConfirmed = false, identification = null, vehicleSessionActive = false,
            detectedProtocol = null, protocolDetectionSource = null,
            moduleHistorysBusy = false, moduleHistorysError = null) }
        return true
    }
    @Synchronized fun publishLinkProtocol(generation: Long, protocol: ObdProtocol?, source: String): Boolean {
        if (!liveLink || generation != linkGeneration) return false
        update { it.copy(detectedProtocol = protocol, protocolDetectionSource = source) }
        return true
    }
    @Synchronized fun offerLinkIdentification(generation: Long, value: VehicleIdentification): Boolean {
        if (!liveLink || generation != linkGeneration) return false
        offerIdentification(value)
        return true
    }
    @Synchronized fun commitLinkIdentity(generation: Long, vehicleId: String, protocol: ObdProtocol, source: String): Boolean {
        if (!liveLink || generation != linkGeneration || activeVehicle?.id != vehicleId) return false
        update { it.copy(identityConfirmed = true, identification = null, vehicleSessionActive = true,
            detectedProtocol = protocol, protocolDetectionSource = source) }
        return true
    }
    @Synchronized fun confirmVehicle(token: String, vehicleId: String?, draft: VehicleDraft?): Vehicle {
        val proposal = requireNotNull(state.value.identification) { "No hay identificación pendiente" }
        require(proposal.token == token) { "La conexión ha cambiado; confirma la identificación actual" }
        val vin = VinIdentity.requireSingle(proposal.vins)
        var selected = vehicleId?.let { requireNotNull(vehicles.get(it)) } ?: createVehicle(requireNotNull(draft))
        require(selected.vin != null || canAssociateUnidentifiedVehicle(selected.id)) {
            "Esta ficha contiene datos anteriores sin VIN. Crea un vehículo nuevo para no mezclar históricos."
        }
        require(selected.vin == null || selected.vin == vin) { "El VIN no coincide con este vehículo" }
        require(vehicles.findByVin(vin)?.id.let { it == null || it == selected.id }) { "El VIN pertenece a otro vehículo" }
        if (selected.vin == null) selected = vehicles.save(selected.copy(vin = vin))
        activateVehicle(selected.id)
        return selected
    }
    fun canAssociateUnidentifiedVehicle(id: String): Boolean {
        val vehicle = vehicles.get(id) ?: return false
        if (vehicle.vin != null) return false
        val directory = java.io.File(vehicles.storageContext(id).filesDir, "diagnostics")
        if (!directory.exists()) return true
        val transient = setOf("app-events.jsonl", "connection-trace.jsonl", "archive-metadata.json",
            "runtime-context-latest.json", "device.json")
        val journalDirectory = java.io.File(directory, "journal")
        val transientSnapshots = setOf("archive-metadata.json", "runtime-context-latest.json", "device.json")
        return directory.walkTopDown().filter { it.isFile }.all { file ->
            if (file.parentFile == directory) file.name in transient &&
                (file.name != "app-events.jsonl" || file.useLines { rows -> rows.none { it.contains("user_note") } })
            else if (file.parentFile == journalDirectory && file.name.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}\\.jsonl"))) {
                // Creating/selecting a blank vehicle journals its metadata before its VIN is read.
                runCatching { file.useLines { rows -> rows.all { line ->
                    val row = org.json.JSONObject(line)
                    row.length() == 4 && (row.get("schema_version") as? Number)?.toDouble() == 1.0 &&
                        runCatching { java.time.Instant.parse(row.getString("utc")) }.isSuccess &&
                        row.getString("path") in transientSnapshots &&
                        !row.getJSONObject("snapshot").toString().contains("user_note")
                } } }.getOrDefault(false)
            } else false
        }
    }
    fun saveFaultReport(report: FaultReport) {
        check(state.value.identityConfirmed) { "Confirma primero el vehículo" }
        store.saveFaultReport(report); update { it.copy(faultReport = report, faultsBusy = false) }
    }
    @Volatile var pendingIdentification: DiagnosticStore? = null
        private set
    fun discoveryStore(): DiagnosticStore = DiagnosticStore(VehicleStorageContext(requireNotNull(managementContext), "discovery-${java.util.UUID.randomUUID()}"))
        .also { pendingIdentification = it }
    fun adoptDiscovery(discovery: DiagnosticStore) {
        store.importIdentification(discovery)
        if (pendingIdentification === discovery) pendingIdentification = null
    }
    companion object {
        fun create(context: Context): AppRepository {
            val registry = VehicleRegistry(context)
            val initial = registry.activeId?.let(registry::storageContext) ?: VehicleStorageContext(context, "unassigned")
            val settings = TankSettingsPersistence(initial)
            val diagnostic = DiagnosticStore(initial, settings)
            val vehicle = registry.activeId?.let(registry::get)
            val heater = vehicle?.auxiliaryFuelConsumerPresent ?: false
            val supply = vehicle?.heaterFuelSupply ?: HeaterFuelSupply.UNKNOWN
            val repository = AppRepository(context, diagnostic, Refueling(RefuelStore(initial, heater, supply), diagnostic, heater, supply),
                ConfigureTank(settings), settings.load(), ObserveParkedFuel(ParkedFuelPersistence(initial, diagnostic), settings.load()), HeaterLog(HeaterStore(initial)))
            repository.managementContext = context; repository.vehicles = registry
            repository.workspaceContext = initial; repository.vehiclePreferences = initial.getSharedPreferences("jumper", Context.MODE_PRIVATE)
            registry.activeId?.let(repository::activateVehicle)
            return repository
        }
    }

}
