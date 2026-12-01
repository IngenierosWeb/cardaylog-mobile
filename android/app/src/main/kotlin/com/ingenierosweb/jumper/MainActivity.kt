package com.ingenierosweb.jumper

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.companion.*
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.*
import com.ingenierosweb.jumper.infrastructure.*
import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.presentation.*
import kotlinx.coroutines.*
import java.io.File
import java.time.Instant

class MainActivity : ComponentActivity() {
    private val repository get() = (application as JumperApplication).repository
    private val appRuntime get() = application as JumperApplication
    private val scope = MainScope()
    private val garage by lazy { GarageBrowser(repository, scope) }
    private var exportGarageSnapshot: AppState? = null
    private val mapTiles by lazy { CachedMapTileSource(applicationContext) }
    private var pendingOperation: AppOperation? = null
    private var exportStore: DiagnosticStore? = null
    private var exportPending = false
    private var pending: (() -> Unit)? = null
    private var exportSessionId: String? = null
    private var exportVehicleId: String? = null
    private var tripLoadJob: Job? = null
    private var routeLoadJob: Job? = null
    private var routeLoadVehicleId: String? = null
    private var routeLoadRevision = 0L
    private var permissionRevision by mutableIntStateOf(0)
    private var historyPickerTarget: VictronHistoryTarget? = null
    private val historyCsv = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = historyPickerTarget
        historyPickerTarget = null
        if (uri == null || target == null) {
            appRuntime.historyImports.cancel()
        } else {
            val resolver = applicationContext.contentResolver
            appRuntime.historyImports.prepare(target, {
                resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }.orEmpty()
            }) { checkNotNull(resolver.openInputStream(uri)) }
        }
    }
    private val energyPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (granted(Manifest.permission.BLUETOOTH_CONNECT) && granted(Manifest.permission.BLUETOOTH_SCAN)) launchEnergyService()
        else repository.feedback("Permiso Bluetooth pendiente para batería y solar. Puedes concederlo desde los ajustes de CarDayLog.")
        permissionRevision++
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = pending; pending = null
        val operation = pendingOperation; pendingOperation = null
        if (action == null) { permissionRevision++; startAutomaticMonitoring(); return@registerForActivityResult }
        if (granted(Manifest.permission.BLUETOOTH_CONNECT) &&
            (operation != AppOperation.START_TRIP || granted(Manifest.permission.ACCESS_FINE_LOCATION))) action?.invoke()
        else {
            operation?.let(repository::endOperation)
            val current = repository.state.value
            if (operation != AppOperation.START_TRIP || !current.identityConfirmed || !current.vehicleSessionActive)
                repository.setConnection(ConnectionStatus(ConnectionPhase.ERROR, "Permiso denegado"))
            repository.feedback("Permiso denegado. Concede Bluetooth y, para viajar, ubicación precisa.")
        }
        permissionRevision++
    }
    private val saveZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val selectedSession = exportSessionId
        val selectedVehicle = exportVehicleId
        val store = exportStore
        val garageSnapshot = exportGarageSnapshot
        exportGarageSnapshot = null
        exportPending = false
        exportSessionId = null; exportVehicleId = null; exportStore = null
        if (uri == null) {
            repository.endOperation(AppOperation.EXPORT)
            repository.feedback("Exportación cancelada")
        } else scope.launch {
            try {
                check(store != null && (garageSnapshot?.activeVehicle?.id == selectedVehicle ||
                    repository.activeVehicle?.id == selectedVehicle && repository.store === store)) {
                    "Ha cambiado el vehículo; vuelve a exportar su diagnóstico"
                }
                withContext(Dispatchers.IO) {
                    val plan = if (garageSnapshot != null) store.prepareExport(selectedSession) else repository.inVehicleContext(selectedVehicle, store) {
                        val snapshot = repository.state.value
                        val environment = AndroidBackgroundReadiness.collect(this@MainActivity, snapshot)
                        store.prepareExport(selectedSession, if (selectedSession == null) repository.pendingIdentification else null,
                            diagnosticRuntimeContext(snapshot, environment))
                    }
                    checkNotNull(contentResolver.openOutputStream(uri)).use(plan::writeTo)
                }
                if (repository.store === store) repository.feedback("ZIP guardado. Ya puedes compartirlo.")
            } catch (cancelled: CancellationException) {
                repository.feedback("Exportación interrumpida; vuelve a guardar el ZIP")
                throw cancelled
            } catch (error: Exception) { repository.feedback(error.message ?: "No se pudo guardar el ZIP") }
            finally { repository.endOperation(AppOperation.EXPORT) }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString("garage_vehicle_id")?.takeIf { repository.vehicles.get(it) != null }?.let(garage::select)
        historyPickerTarget = runCatching { savedInstanceState?.getString("history_vehicle_id")?.let { id ->
            VictronHistoryTarget(id, savedInstanceState.getString("history_vehicle_name").orEmpty(),
                savedInstanceState.getString("history_equipment_name").orEmpty(),
                com.ingenierosweb.jumper.domain.VictronDeviceKind.valueOf(savedInstanceState.getString("history_equipment_kind").orEmpty()))
        } }.getOrNull()
        historyPickerTarget?.let { if (appRuntime.historyImports.state.value.target == null) runCatching { appRuntime.historyImports.select(it) } }
        exportSessionId = savedInstanceState?.getString("export_session")
        exportVehicleId = savedInstanceState?.getString("export_vehicle")
        exportPending = savedInstanceState?.getBoolean("export_pending") == true
        if (exportPending && exportVehicleId == repository.activeVehicle?.id &&
            savedInstanceState?.getInt("export_store") == System.identityHashCode(repository.store)) {
            exportStore = repository.store
            repository.beginOperation(AppOperation.EXPORT)
        }
        enableEdgeToEdge()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { appRuntime.cloud.accountLink.monitor() }
        }
        scope.launch(Dispatchers.IO) { repository.store.event("app_open", "Interfaz abierta") }
        setContent {
            val state by repository.state.collectAsStateWithLifecycle()
            val garageState by garage.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.activeVehicle?.id, state.vehicles) {
                if (garage.selectedId == null) state.activeVehicle?.id?.let(garage::select)
                else garage.refresh()
            }
            val archive by appRuntime.cloud.state.collectAsStateWithLifecycle()
            val link by appRuntime.cloud.accountLink.state.collectAsStateWithLifecycle()
            val remote by appRuntime.remote.state.collectAsStateWithLifecycle()
            val historyImport by appRuntime.historyImports.state.collectAsStateWithLifecycle()
            val energyRuntime = remember(garageState?.activeVehicle?.id, state.activeVehicle?.id) {
                (garageState?.activeVehicle ?: state.activeVehicle)?.takeIf { it.victronPresence != com.ingenierosweb.jumper.domain.EquipmentPresence.ABSENT }?.id?.let { runCatching { appRuntime.energy.runtime(it) }.getOrNull() }
            }
            val energy = energyRuntime?.state?.collectAsStateWithLifecycle()?.value
            val revision = permissionRevision
            val environment = remember(revision, state.autoStart, state.monitoringPaused, state.linkedAddress, state.presenceRegistration) {
                AndroidBackgroundReadiness.collect(this@MainActivity, state)
            }
            val readiness = remember(environment) { BackgroundReadiness.evaluate(environment) }
            LaunchedEffect(environment, state.activeVehicle, state.detectedProtocol, state.protocolDetectionSource, state.identityConfirmed, state.adapterFirmwareReadUtc,
                archive.enabled, archive.lastSuccessMs, energy?.enabled, energy?.scanning) {
                repository.update { if (it.backgroundReadiness == readiness) it else it.copy(backgroundReadiness = readiness) }
            }
            JumperApp(state, AppActions(
                vehicle = VehicleActions(
                    pair = { requestPair() },
                    connect = { requestConnection(TripService.CONNECT) }),
                journey = JourneyActions(
                    start = { requestConnection(TripService.START) },
                    stop = { stopConnection() },
                    configureTank = { capacity, trusted ->
                        runIo(AppOperation.TANK_SAVE, "Ajustes del depósito guardados") { context -> context.mutate { repository.configureTank(capacity, trusted) } }
                    },
                    resetConsumptionSegment = {
                        if (repository.state.value.recording)
                            startService(Intent(this, TripService::class.java).setAction(TripService.RESET_CONSUMPTION))
                    }),
                refueling = RefuelingActions(
                    confirmPetrolEngine = { cc ->
                        runIo(AppOperation.TANK_SAVE, "Motor guardado. Validando consumo") { context ->
                            context.mutate { repository.confirmPetrolEngine(cc) }
                            startService(Intent(this, TripService::class.java).setAction(TripService.APPLY_FUEL_ENGINE))
                        }
                    },
                    addRefuel = { odometer, liters, full, pricePerLiter, useVehicleOdometer ->
                        runIo(AppOperation.REFUEL_SAVE, "Repostaje guardado") { context ->
                            context.mutate { repository.addRefuel(odometer, liters, full, pricePerLiter, useVehicleOdometer) }
                            if (repository.state.value.recording) startService(Intent(this, TripService::class.java).setAction(TripService.REFUELED))
                        }
                    },
                    removeLastRefuel = { runIo(AppOperation.REFUEL_DELETE, "Último repostaje corregido") { context -> context.mutate { repository.removeLastRefuel() } } }),
                heater = HeaterActions(
                    save = { draft, id -> runIo(AppOperation.HEATER_SAVE, "Calefacción guardada") { context -> context.mutate { repository.saveHeaterUsage(draft, id) } } },
                    remove = { id -> runIo(AppOperation.HEATER_DELETE, "Registro de calefacción eliminado") { context -> context.mutate { repository.removeHeaterUsage(id) } } }),
                history = HistoryActions(
                    openTrip = { openTrip(it) },
                    closeTrip = {
                        val loading = repository.state.value.tripLoading
                        tripLoadJob?.cancel()
                        routeLoadJob?.cancel(); routeLoadRevision++
                        repository.update { it.copy(selectedTrip = null, tripLoading = false, routeHistoryLoading = false) }
                        if (loading) repository.feedback("Carga del viaje cancelada")
                    },
                    exportTrip = { saveDiagnostics(it) }, save = { saveDiagnostics() }, loadMap = { loadHistoryMap() }),
                diagnostics = DiagnosticsActions(
                    save = { saveDiagnostics() }, share = { shareDiagnostics() },
                    settings = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) },
                    automatic = { enabled ->
                        if (enabled && state.linkedAddress == null) repository.feedback("Primero vincula tu OpenDiag")
                        else {
                            repository.autoStart(enabled)
                            if (enabled) observeAdapter(this, repository)
                            else runCatching {
                                @Suppress("DEPRECATION")
                                state.linkedAddress?.let { getSystemService(CompanionDeviceManager::class.java).stopObservingDevicePresence(it) }
                            }
                        }
                    },
                    note = { note -> val store = repository.store; runIo(AppOperation.NOTE_SAVE, "Nota guardada") { context -> store.event("user_note", note) } },
                    dismiss = { repository.update { it.copy(message = null) } },
                    scanFaults = { serviceOperation(AppOperation.SCAN_FAULTS, TripService.ACTION_SCAN_FAULTS) },
                    repairBackground = { repairBackground(it) }),
                management = VehicleManagementActions(
                    inspectOther = { requestOtherVehicle() },
                    save = { draft, id -> runIo(AppOperation.VEHICLE_SAVE, "Vehículo guardado") { context ->
                        context.mutate { repository.saveVehicle(draft, id) }; garage.refresh()
                    } },
                    select = { id ->
                        garage.select(id)
                    },
                    lookupVin = { lookupGarageVin() },
                    disconnect = { stopConnection() },
                    confirm = { token, id, draft ->
                        runIo(AppOperation.VEHICLE_CONFIRM, "Confirmación enviada", serviceOwned = true) { context ->
                            val target = if (draft != null) context.mutate { repository.saveVehicle(draft, null).id } else id
                            vehicleIntent(TripService.ACTION_CONFIRM_VEHICLE, target, token, alreadyBegun = true)
                        }
                    }, canAssociate = { repository.canAssociateUnidentifiedVehicle(it) }),
                energy = EnergyActions(
                    save = { address, name, kind, key -> changeEnergy { it.saveDevice(address, name, kind, key) } },
                    remove = { address -> changeEnergy { it.removeDevice(address) } },
                    enabled = { enabled -> changeEnergy { it.setEnabled(enabled) } },
                    refresh = { changeEnergy { it.retryHistory() } },
                    importHistory = { kind, name ->
                        (garageState?.activeVehicle ?: repository.activeVehicle)?.let { vehicle ->
                            val selected = VictronHistoryTarget(vehicle.id, vehicle.name, name, kind)
                            runCatching {
                                if (appRuntime.historyImports.select(selected)) chooseHistoryCsv(selected)
                            }.onFailure { repository.feedback("Indica un nombre de equipo de hasta 80 caracteres") }
                        }
                    }),
                archive = ArchiveActions(
                    configure = { endpoint, token, enabled -> appRuntime.cloud.configure(endpoint, token, enabled) },
                    send = { appRuntime.cloud.resumeAndSendFromInterface() }, cancel = { appRuntime.cloud.cancel() })
            ), backgroundAllowed = granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                bluetoothAllowed = granted(Manifest.permission.BLUETOOTH_CONNECT), mapTiles = mapTiles,
                energyState = energy, archiveState = archive, documents = { vehicle -> VehicleDocumentsFeature(vehicle) },
                archiveAccount = {
                    com.ingenierosweb.jumper.presentation.organisms.ArchiveAccountPanel(archive, link,
                        start = { scope.launch { appRuntime.cloud.accountLink.start()?.let(::openAccountLink) } },
                        open = ::openAccountLink,
                        confirm = { scope.launch { appRuntime.cloud.accountLink.confirm() } },
                        cancel = { scope.launch { appRuntime.cloud.accountLink.cancel() } })
                }, garageState = garageState,
                vehicleHistory = { vehicle, section -> VehicleDocumentsFeature(vehicle, section,
                    com.ingenierosweb.jumper.application.GarageViewState.combine(garageState ?: state, state).refuels) },
                remoteControl = { com.ingenierosweb.jumper.presentation.organisms.RemoteControlPanel(remote, appRuntime.remote::enabled, appRuntime.remote::cancelPending) },
                garageHistory = HistoryActions(garage::openTrip, garage::closeTrip,
                    { saveGarageDiagnostics(it) }, { saveGarageDiagnostics() }, garage::loadMap),
                onGarageConnect = { connectGarageVehicle() },
                garageHeater = HeaterActions(garage::saveHeater, garage::removeHeater),
                garageDiagnostics = DiagnosticsActions(
                    save = { saveGarageDiagnostics() }, share = { shareGarageDiagnostics() },
                    settings = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) },
                    automatic = { repository.autoStart(it) }, note = garage::note, dismiss = {},
                    scanFaults = {
                        if (garage.selectedId == repository.activeVehicle?.id) serviceOperation(AppOperation.SCAN_FAULTS, TripService.ACTION_SCAN_FAULTS)
                        else repository.feedback("Conecta este vehículo para leer sus averías actuales")
                    }, repairBackground = { repairBackground(it) }))
            if (historyImport.target != null) com.ingenierosweb.jumper.presentation.design.JumperTheme {
                com.ingenierosweb.jumper.presentation.organisms.VictronHistoryImportDialog(historyImport,
                    onConfirm = { appRuntime.historyImports.confirm() },
                    onDismiss = { appRuntime.historyImports.cancel() },
                    onChooseAgain = { historyImport.target?.let(::chooseHistoryCsv) })
            }
        }
    }
    private fun chooseHistoryCsv(target: VictronHistoryTarget) {
        historyPickerTarget = target
        historyCsv.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "application/octet-stream"))
    }
    override fun onStart() {
        super.onStart()
        repository.interfaceStarted()
        appRuntime.cloud.interfaceStarted()
    }
    override fun onStop() {
        appRuntime.cloud.interfaceStopped()
        repository.interfaceStopped()
        super.onStop()
    }
    private fun openAccountLink(code: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(ArchiveAccountLink.browserUrl(code)))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        try { startActivity(intent) }
        catch (_: android.content.ActivityNotFoundException) {
            repository.feedback("Abre cardaylog-web.vercel.app/vincular.html en un navegador e introduce el código de este móvil.")
        }
    }

    override fun onResume() {
        super.onResume()
        permissionRevision++
        if (repository.state.value.autoStart && !repository.state.value.monitoringPaused) observeAdapter(this, repository)
        startAutomaticMonitoring()
        startEnergyCapture(requestPermissions = false)
    }

    private fun changeEnergy(action: (VictronRuntime) -> Unit) {
        val selected = garage.selectedId ?: repository.activeVehicle?.id ?: run { repository.feedback("Abre una ficha del garaje antes de configurar Victron"); return }
        if (repository.vehicles.get(selected)?.victronPresence == com.ingenierosweb.jumper.domain.EquipmentPresence.ABSENT) {
            repository.feedback("Esta ficha está configurada sin Victron. Cambia el equipamiento para añadirlo."); return
        }
        val runtime = appRuntime.energy.runtime(selected)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action(runtime) }
                if (runtime.state.value.enabled) startEnergyCapture(requestPermissions = true)
            } catch (_: Exception) { repository.feedback("No se pudo guardar la configuración de energía") }
        }
    }

    private fun startEnergyCapture(requestPermissions: Boolean) {
        if (appRuntime.energy.enabled().isEmpty()) return
        val needed = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN).filter { !granted(it) }
        if (needed.isEmpty()) launchEnergyService()
        else if (requestPermissions) energyPermissions.launch(needed.toTypedArray())
    }

    private fun launchEnergyService() {
        runCatching { ContextCompat.startForegroundService(this, Intent(this, EnergyMonitorService::class.java)) }
            .onFailure { repository.feedback("Android no permitió registrar energía en segundo plano. Revisa los permisos de CarDayLog.") }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) permissionRevision++
    }

    private fun repairBackground(requirement: BackgroundRequirement) {
        when (requirement) {
            BackgroundRequirement.AUTO_ENABLE -> {
                if (repository.state.value.linkedAddress == null) requestPair()
                else { repository.autoStart(true); observeAdapter(this, repository); permissionRevision++ }
            }
            BackgroundRequirement.RESUME -> {
                repository.pauseObservation(false)
                if (repository.state.value.autoStart) observeAdapter(this, repository)
                startAutomaticMonitoring()
                permissionRevision++
            }
            BackgroundRequirement.PAIR -> requestPair()
            BackgroundRequirement.OBSERVATION -> {
                repository.pauseObservation(false)
                repository.autoStart(true)
                val environment = AndroidBackgroundReadiness.collect(this, repository.state.value)
                if (!environment.adapterLinked || !environment.associated) requestPair() else observeAdapter(this, repository)
                permissionRevision++
            }
            BackgroundRequirement.BLUETOOTH -> if (!granted(Manifest.permission.BLUETOOTH_CONNECT) || !granted(Manifest.permission.BLUETOOTH_SCAN))
                repairPermissions(listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
                else openRepairSettings(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            BackgroundRequirement.LOCATION_PERMISSION -> repairPermissions(listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            BackgroundRequirement.BACKGROUND_LOCATION -> {
                repository.feedback("En Permisos → Ubicación, selecciona Permitir siempre para iniciar GPS sin abrir la app.")
                openRepairSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            BackgroundRequirement.LOCATION_SERVICE -> openRepairSettings(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            BackgroundRequirement.NOTIFICATIONS -> openRepairSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            BackgroundRequirement.BATTERY -> openRepairSettings(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    private fun repairPermissions(required: List<String>) {
        val missing = required.filterNot(::granted)
        if (missing.isEmpty()) { permissionRevision++; return }
        val history = getSharedPreferences("permission-help", MODE_PRIVATE)
        if (missing.any { history.getBoolean(it, false) && !shouldShowRequestPermissionRationale(it) }) {
            repository.feedback("Android requiere cambiar este permiso desde los ajustes de la app.")
            openRepairSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            return
        }
        history.edit().also { editor -> missing.forEach { editor.putBoolean(it, true) } }.apply()
        permissions.launch(required.toTypedArray())
    }

    private fun openRepairSettings(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure { failure ->
            repository.store.event("settings_fallback", intent.action.orEmpty(), failure)
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                .onFailure { repository.feedback("No se pudieron abrir los ajustes. Ábrelos desde Android → Aplicaciones → CarDayLog.") }
        }
    }
    private fun startAutomaticMonitoring() {
        val state = repository.state.value
        if (state.monitoringPaused || state.vehicleSessionActive || state.connectionStatus.inProgress ||
            AppOperation.PAIR in state.operations || AppOperation.START_TRIP in state.operations || AppOperation.STOP_TRIP in state.operations ||
            state.connectionStatus.phase == ConnectionPhase.DISCONNECTING) return
        if (repository.state.value.linkedAddress != null &&
            granted(Manifest.permission.BLUETOOTH_CONNECT) && granted(Manifest.permission.ACCESS_FINE_LOCATION) &&
            getSystemService(android.location.LocationManager::class.java).isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)) {
            launchService(TripService.OBSERVE)
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("garage_vehicle_id", garage.selectedId)
        historyPickerTarget?.let {
            outState.putString("history_vehicle_id", it.vehicleId)
            outState.putString("history_vehicle_name", it.vehicleName)
            outState.putString("history_equipment_name", it.equipmentName)
            outState.putString("history_equipment_kind", it.kind.name)
        }
        outState.putInt("export_store", exportStore?.let(System::identityHashCode) ?: 0)
        outState.putBoolean("export_pending", exportPending)
        outState.putString("export_session", exportSessionId)
        outState.putString("export_vehicle", exportVehicleId)
        super.onSaveInstanceState(outState)
    }
    private fun saveDiagnostics(sessionId: String? = null) {
        if (!repository.beginOperation(AppOperation.EXPORT)) return
        exportPending = true
        val (store, snapshot) = repository.diagnosticSnapshot()
        exportStore = store
        exportSessionId = sessionId
        exportVehicleId = snapshot.activeVehicle?.id
        try { saveZip.launch(if (sessionId == null) "cardaylog-diagnostico-" + Instant.now().toString().replace(":", "-") + ".zip"
            else "cardaylog-viaje-$sessionId.zip")
        } catch (error: Exception) {
            exportPending = false; exportStore = null
            repository.endOperation(AppOperation.EXPORT)
            repository.feedback("No se pudo abrir el selector de exportación")
        }
    }
    private fun loadHistoryMap() {
        val vehicleId = repository.activeVehicle?.id ?: return
        if (routeLoadJob?.isActive == true && routeLoadVehicleId == vehicleId) return
        routeLoadJob?.cancel()
        val revision = ++routeLoadRevision
        routeLoadVehicleId = vehicleId
        val store = repository.store
        fun current() = revision == routeLoadRevision && repository.store === store && repository.activeVehicle?.id == vehicleId
        routeLoadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.update { it.copy(routeHistoryLoading = true, routeHistoryError = null) }
            try {
                val routes = runInterruptible(Dispatchers.IO) { store.routes(vehicleId) }
                if (current()) repository.update { it.copy(routeHistory = routes) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (current()) repository.update { it.copy(routeHistoryError = "No se pudieron cargar los recorridos. Puedes volver a intentarlo.") }
                store.event("history_map_load_failed", "No se pudieron leer los puntos GPS", error)
            } finally {
                if (current()) repository.update { it.copy(routeHistoryLoading = false) }
            }
        }
    }

    private fun openTrip(id: String) {
        if (!repository.beginOperation(AppOperation.TRIP_LOAD)) return
        val vehicleId = repository.activeVehicle?.id
        val store = repository.store
        tripLoadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.update { it.copy(selectedTrip = null, tripLoading = true) }
            try {
                val trip = withContext(Dispatchers.IO) { store.details(id) }
                if (repository.activeVehicle?.id != vehicleId || repository.store !== store) return@launch
                repository.update { it.copy(selectedTrip = trip, tripLoading = false) }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (repository.activeVehicle?.id != vehicleId || repository.store !== store) return@launch
                repository.update { it.copy(tripLoading = false) }
                repository.feedback("No se pudo abrir el viaje: ${error.message.orEmpty()}")
            } finally {
                if (repository.store === store) repository.update { it.copy(tripLoading = false) }
                repository.endOperation(AppOperation.TRIP_LOAD)
            }
        }
    }
    private fun diagnosticRuntimeContext(snapshot: AppState, environment: BackgroundEnvironment) = RuntimeContextJson.encode(
        snapshot, environment, appRuntime.cloud.state.value,
        snapshot.activeVehicle?.id?.let { runCatching { appRuntime.energy.runtime(it).state.value }.getOrNull() })

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    private fun withPermissions(location: Boolean, operation: AppOperation?, scan: Boolean = true, preserveConnection: Boolean = false, action: () -> Unit) {
        if (pending != null) {
            operation?.let(repository::endOperation)
            repository.feedback("Responde primero a la solicitud de permisos pendiente")
            return
        }
        val wanted = mutableListOf(Manifest.permission.BLUETOOTH_CONNECT)
        if (scan) wanted += Manifest.permission.BLUETOOTH_SCAN
        if (location) wanted += listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { !granted(it) }
        if (missing.isEmpty()) action() else {
            if (!preserveConnection) repository.setConnection(ConnectionStatus(ConnectionPhase.WAITING_PERMISSION))
            pending = action; pendingOperation = operation
            try { permissions.launch(missing.toTypedArray()) }
            catch (error: Exception) {
                pending = null; pendingOperation = null; operation?.let(repository::endOperation)
                repository.setConnection(ConnectionStatus(ConnectionPhase.ERROR, "No se pudieron solicitar permisos"))
                repository.feedback("Android no permitió solicitar los permisos")
            }
        }
    }
    private fun lookupGarageVin() {
        val vehicle = garage.state.value?.activeVehicle ?: repository.activeVehicle ?: return
        val vin = vehicle.vin ?: return
        if (!repository.beginOperation(AppOperation.VIN_LOOKUP)) return
        scope.launch {
            try {
                val details = withContext(Dispatchers.IO) { VinVehicleLookup.lookup(vin) }
                val current = repository.vehicles.get(vehicle.id) ?: return@launch
                check(current.vin == vin) { "La identidad de la ficha ha cambiado" }
                withContext(Dispatchers.IO) {
                    repository.saveVehicle(com.ingenierosweb.jumper.domain.VehicleDraft(
                        current.name, current.make.ifBlank { details.make }, current.model.ifBlank { details.model },
                        current.year.ifBlank { details.year }, current.owned, current.profile, current.protocol,
                        current.heaterPresent, current.heaterPresence, current.victronPresence, current.heaterFuelSupply), current.id)
                }
                garage.refresh()
                repository.feedback(details.message)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { repository.feedback(error.message ?: "No se pudo consultar el VIN") }
            finally { repository.endOperation(AppOperation.VIN_LOOKUP) }
        }
    }

    private fun shareGarageDiagnostics() {
        val snapshot = garage.state.value ?: return
        val store = garage.storeForSelection() ?: return
        if (!repository.beginOperation(AppOperation.EXPORT)) return
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    store.setVehicleDescriptor(checkNotNull(snapshot.activeVehicle))
                    val plan = store.prepareExport()
                    File(cacheDir, "exports").mkdirs()
                    File(cacheDir, "exports/garage-${System.currentTimeMillis()}.zip").also { it.outputStream().use(plan::writeTo) }
                }
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartir diagnóstico"))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { repository.feedback("No se pudo compartir el diagnóstico de esta ficha") }
            finally { repository.endOperation(AppOperation.EXPORT) }
        }
    }

    private fun saveGarageDiagnostics(sessionId: String? = null) {
        val snapshot = garage.state.value ?: return
        val store = garage.storeForSelection() ?: return
        if (!repository.beginOperation(AppOperation.EXPORT)) return
        store.setVehicleDescriptor(checkNotNull(snapshot.activeVehicle))
        exportGarageSnapshot = snapshot
        exportStore = store; exportSessionId = sessionId; exportVehicleId = snapshot.activeVehicle?.id; exportPending = true
        try { saveZip.launch(if (sessionId == null) "cardaylog-diagnostico-${snapshot.activeVehicle?.name}.zip" else "cardaylog-viaje-$sessionId.zip") }
        catch (_: Exception) { exportGarageSnapshot = null; exportStore = null; exportPending = false; repository.endOperation(AppOperation.EXPORT) }
    }

    private fun connectGarageVehicle() {
        val id = garage.selectedId ?: repository.activeVehicle?.id ?: return
        if (repository.state.value.vehicleSessionActive || repository.state.value.recording) {
            repository.feedback("Desconecta la sesión actual antes de conectar otro vehículo"); return
        }
        withPermissions(false, null, scan = true) {
            runCatching { vehicleIntent(TripService.ACTION_SELECT_VEHICLE, id, connect = true) }
                .onFailure { repository.feedback(it.message ?: "No se pudo conectar el vehículo") }
        }
    }

    private fun vehicleIntent(action: String, id: String?, token: String? = null, alreadyBegun: Boolean = false, connect: Boolean = false) {
        val operation = if (action == TripService.ACTION_SELECT_VEHICLE) AppOperation.VEHICLE_SWITCH else AppOperation.VEHICLE_CONFIRM
        if (!alreadyBegun && !repository.beginOperation(operation)) return
        try {
            val intent = Intent(this, TripService::class.java).setAction(action)
                .putExtra(TripService.EXTRA_VEHICLE_ID, id).putExtra(TripService.EXTRA_IDENTITY_TOKEN, token)
                .putExtra(TripService.EXTRA_CONNECT_AFTER_SELECT, connect)
            if (ServiceStartPolicy.forRequest(action, connectAfterSelect = connect).foreground)
                ContextCompat.startForegroundService(this, intent)
            else startService(intent)
        } catch (error: Exception) {
            repository.endOperation(operation)
            throw IllegalStateException("No se pudo cambiar la identidad del vehículo", error)
        }
    }
    private fun launchService(action: String) {
        runCatching { ContextCompat.startForegroundService(this, Intent(this, TripService::class.java).setAction(action)) }
            .onFailure {
                repository.endOperation(AppOperation.START_TRIP)
                if (action == TripService.CONNECT_OTHER) repository.endOperation(AppOperation.VEHICLE_DISCOVERY)
                repository.setConnection(ConnectionStatus(ConnectionPhase.ERROR))
                repository.feedback("Android no ha permitido iniciar el servicio")
            }
    }
    private fun pair() {
        if (repository.state.value.recording) { finishPair("Finaliza el viaje antes de cambiar el adaptador"); return }
        repository.setConnection(ConnectionStatus(ConnectionPhase.PAIRING))
        runCatching {
            val filter = BluetoothLeDeviceFilter.Builder().setScanFilter(
                android.bluetooth.le.ScanFilter.Builder().setServiceUuid(ParcelUuid(BleElmTransport.SERVICE)).build()).build()
            val request = AssociationRequest.Builder().addDeviceFilter(filter).setSingleDevice(false).build()
            getSystemService(CompanionDeviceManager::class.java).associate(request, object : CompanionDeviceManager.Callback() {
                @Deprecated("Legacy callback")
                override fun onDeviceFound(chooser: android.content.IntentSender) { openChooser(chooser) }
                override fun onAssociationPending(chooser: android.content.IntentSender) { openChooser(chooser) }
                override fun onAssociationCreated(info: AssociationInfo) {
                    if (isDestroyed || AppOperation.PAIR !in repository.state.value.operations) return
                    if (Build.VERSION.SDK_INT >= 33) {
                        val address = info.deviceMacAddress?.toString()
                        if (address != null) scope.launch {
                            withContext(Dispatchers.IO) { repository.link(address) }
                            finishPair("OpenDiag vinculado")
                            if (repository.state.value.autoStart) observeAdapter(this@MainActivity, repository)
                            startAutomaticMonitoring()
                        } else finishPair("No se recibió la dirección del adaptador")
                    }
                }
                override fun onFailure(error: CharSequence?) { finishPair("No se pudo vincular: ${error ?: "sin respuesta"}") }
            }, Handler(Looper.getMainLooper()))
        }.onFailure { finishPair("No se pudo abrir el selector de OpenDiag") }
    }
    private fun openChooser(chooser: android.content.IntentSender) {
        runCatching { startIntentSenderForResult(chooser, 42, null, 0, 0, 0) }.onFailure { finishPair("No se pudo seleccionar el adaptador") }
    }
    @Deprecated("Companion association result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42 && (isDestroyed || AppOperation.PAIR !in repository.state.value.operations)) return
        if (requestCode == 42 && resultCode != Activity.RESULT_OK) finishPair("Vinculación cancelada")
        if (requestCode == 42 && resultCode == Activity.RESULT_OK) {
            val selected = if (Build.VERSION.SDK_INT >= 33)
                data?.getParcelableExtra(CompanionDeviceManager.EXTRA_DEVICE, android.os.Parcelable::class.java)
                else @Suppress("DEPRECATION") data?.getParcelableExtra<android.os.Parcelable>(CompanionDeviceManager.EXTRA_DEVICE)
            val device = when (selected) {
                is android.bluetooth.le.ScanResult -> selected.device
                is BluetoothDevice -> selected
                else -> null
            }
            device?.address?.let { address -> scope.launch {
                withContext(Dispatchers.IO) { repository.link(address) }
                finishPair("OpenDiag vinculado")
                if (repository.state.value.autoStart) observeAdapter(this@MainActivity, repository)
                startAutomaticMonitoring()
            } }
            if (device == null && Build.VERSION.SDK_INT < 33) finishPair("No se recibió el adaptador seleccionado")
        }
    }
    private fun shareDiagnostics() {
        runIo(AppOperation.EXPORT, "Selector para compartir abierto") { context ->
            val plan = context.mutate {
                val snapshot = repository.state.value
                val environment = AndroidBackgroundReadiness.collect(this@MainActivity, snapshot)
                context.store.prepareExport(pendingIdentification = repository.pendingIdentification,
                    runtimeContext = diagnosticRuntimeContext(snapshot, environment))
            }
            File(cacheDir, "exports").mkdirs()
            val file = File(cacheDir, "exports/cardaylog-" + System.currentTimeMillis() + ".zip")
            file.outputStream().use(plan::writeTo)
            withContext(Dispatchers.Main) {
                check(repository.store === context.store) { "Ha cambiado el vehículo; vuelve a compartir" }
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartir diagnóstico"))
            }
        }
    }
    private inner class VehicleActionContext(val vehicleId: String?, val store: DiagnosticStore) {
        fun <T> mutate(block: () -> T): T = repository.inVehicleContext(vehicleId, store, block)
    }
    private fun runIo(operation: AppOperation, success: String?, serviceOwned: Boolean = false, work: suspend (VehicleActionContext) -> Unit) {
        val conflicts = when (operation) {
            AppOperation.REFUEL_SAVE, AppOperation.REFUEL_DELETE -> setOf(AppOperation.REFUEL_SAVE, AppOperation.REFUEL_DELETE)
            AppOperation.HEATER_SAVE, AppOperation.HEATER_DELETE -> setOf(AppOperation.HEATER_SAVE, AppOperation.HEATER_DELETE)
            AppOperation.VEHICLE_SAVE, AppOperation.VEHICLE_CONFIRM, AppOperation.VIN_LOOKUP -> setOf(AppOperation.VEHICLE_SAVE, AppOperation.VEHICLE_CONFIRM, AppOperation.VIN_LOOKUP)
            else -> emptySet()
        }
        if (repository.state.value.operations.any { it in conflicts } || !repository.beginOperation(operation)) return
        val (store, snapshot) = repository.diagnosticSnapshot()
        val vehicleId = snapshot.activeVehicle?.id
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var handedOff = false
            try {
                withContext(Dispatchers.IO) {
                    check(repository.store === store && repository.activeVehicle?.id == vehicleId) { "Ha cambiado el vehículo; repite la acción" }
                    work(VehicleActionContext(vehicleId, store))
                }
                handedOff = serviceOwned
                if (success != null && repository.store === store && repository.activeVehicle?.id == vehicleId) repository.feedback(success)
            } catch (cancelled: CancellationException) {
                if (repository.store === store) repository.feedback("Operación interrumpida; comprueba los datos antes de repetir")
                throw cancelled
            } catch (error: Exception) {
                if (repository.store === store) repository.feedback(error.message ?: "No se pudo completar la operación")
            } finally { if (!handedOff) repository.endOperation(operation) }
        }
    }
    private fun requestPair() {
        if (!repository.beginOperation(AppOperation.PAIR)) return
        withPermissions(false, AppOperation.PAIR) { pair() }
    }
    private fun finishPair(message: String) {
        if (isDestroyed || AppOperation.PAIR !in repository.state.value.operations) return
        repository.endOperation(AppOperation.PAIR)
        if (repository.state.value.connectionStatus.phase == ConnectionPhase.PAIRING)
            repository.setConnection(ConnectionStatus(ConnectionPhase.DISCONNECTED))
        repository.feedback(message)
    }
    private fun requestConnection(action: String) {
        val current = repository.state.value
        val readySession = current.identityConfirmed && current.vehicleSessionActive
        if (action == TripService.CONNECT && readySession) return
        val operation = if (action == TripService.START) AppOperation.START_TRIP else null
        if (operation != null && !repository.beginOperation(operation)) return
        if (operation == null && !current.connectionStatus.canConnect) return
        if (action != TripService.START || !readySession)
            repository.setConnection(ConnectionStatus(ConnectionPhase.CONNECTING))
        withPermissions(action == TripService.START || action == TripService.CONNECT, operation, scan = true,
            preserveConnection = action == TripService.START && readySession) {
            val latest = repository.state.value
            if (action != TripService.START || !latest.identityConfirmed || !latest.vehicleSessionActive)
                repository.setConnection(ConnectionStatus(ConnectionPhase.CONNECTING))
            launchService(action)
        }
    }
    private fun requestOtherVehicle() {
        val current = repository.state.value
        if (current.linkedAddress == null) { requestPair(); return }
        if (current.faultsBusy) {
            repository.feedback("Finaliza la lectura de averías antes de conectar otro vehículo.")
            return
        }
        if (!repository.beginOperation(AppOperation.VEHICLE_DISCOVERY)) return
        garage.clear()
        if (!current.recording) repository.beginVehicleDiscovery()
        repository.setConnection(ConnectionStatus(ConnectionPhase.CONNECTING, "Preparando una lectura independiente del otro vehículo."))
        withPermissions(false, AppOperation.VEHICLE_DISCOVERY, scan = true) { launchService(TripService.CONNECT_OTHER) }
    }
    private fun serviceOperation(operation: AppOperation, action: String) {
        if (!repository.beginOperation(operation)) return
        try { ContextCompat.startForegroundService(this, Intent(this, TripService::class.java).setAction(action)) }
        catch (error: Exception) { repository.endOperation(operation); repository.feedback("Android no permitió iniciar la operación") }
    }
    private fun stopConnection() {
        pending = null
        pendingOperation?.let(repository::endOperation)
        pendingOperation = null
        if (!repository.beginOperation(AppOperation.STOP_TRIP)) return
        repository.pauseObservation(true)
        repository.setConnection(ConnectionStatus(ConnectionPhase.DISCONNECTING))
        try { startService(Intent(this, TripService::class.java).setAction(TripService.STOP)) }
        catch (error: Exception) {
            repository.endOperation(AppOperation.STOP_TRIP)
            repository.setConnection(ConnectionStatus(ConnectionPhase.ERROR, "Android no permitió solicitar la desconexión. Vuelve a conectar o cerrar la sesión."))
            repository.feedback("No se pudo solicitar la desconexión")
        }
    }
    override fun onDestroy() {
        val ownsPair = AppOperation.PAIR in repository.state.value.operations
        val ownsPermission = pending != null
        pendingOperation?.let(repository::endOperation)
        repository.endOperation(AppOperation.PAIR)
        repository.endOperation(AppOperation.EXPORT)
        val phase = repository.state.value.connectionStatus.phase
        if ((ownsPermission && phase == ConnectionPhase.WAITING_PERMISSION) ||
            (ownsPair && phase == ConnectionPhase.PAIRING))
            repository.setConnection(ConnectionStatus(ConnectionPhase.DISCONNECTED))
        scope.cancel()
        super.onDestroy()
    }
}
