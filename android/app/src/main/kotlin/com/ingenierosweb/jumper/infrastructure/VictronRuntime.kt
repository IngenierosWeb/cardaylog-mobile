package com.ingenierosweb.jumper.infrastructure

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** Owns the configured advertising receivers for one fixed vehicle, independently of OBD. */
@SuppressLint("MissingPermission")
class VictronRuntime(
    private val context: Context,
    private val vehicleId: String,
    private val onReading: (String, VictronReading) -> Unit = { _, _ -> },
    private val onHistoryBlockPersisted: () -> Unit = {},
    private val onHistoryPersisted: () -> Unit = {},
) {
    private val configuration = runCatching { VictronConfigurationStore(context, vehicleId) }.onFailure { failure("open_configuration", it) }.getOrNull()
    private val readings = VictronReadingStore(context, vehicleId)
    private val mutableState = MutableStateFlow(VictronState(vehicleId))
    val state: StateFlow<VictronState> = mutableState.asStateFlow()
    private val handler = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var callback: ScanCallback? = null
    private var generation = 0L
    private var running = false
    private var nextScanAttemptMs = 0L
    private val previousPackets = mutableMapOf<String, ByteArray>()
    private val lastSeen = mutableMapOf<String, Long>()
    private val invalidKeys = mutableSetOf<String>()
    private val history = VictronHistoryRuntime(context, vehicleId, { device, progress, busy ->
        synchronized(this@VictronRuntime) {
            updateDevice(device.address) { row -> row.copy(historyBusy = busy, historyStatus = progress.detail,
                historySamples = if (progress.updatedEpochMs == 0L) row.historySamples else progress.storedSamples,
                historyProgress = if (progress.phase in setOf("connecting", "waiting") && progress.updatedEpochMs == 0L)
                    (row.historyProgress ?: progress).copy(phase = progress.phase, detail = progress.detail) else progress,
                lastHistorySyncEpochMs = progress.completedEpochMs ?: row.lastHistorySyncEpochMs) }
        }
    }, onBlockPersisted = onHistoryBlockPersisted, onPersisted = onHistoryPersisted)
    private val tick = object : Runnable {
        override fun run() {
            synchronized(this@VictronRuntime) {
                if (!running) return
                if (!canScan()) {
                    stopScan()
                    mutableState.value = mutableState.value.copy(message = "Revisa Bluetooth y el permiso de dispositivos cercanos")
                } else if (callback == null && SystemClock.elapsedRealtime() >= nextScanAttemptMs) beginScan()
                val now = SystemClock.elapsedRealtime()
                mutableState.value = mutableState.value.copy(devices = mutableState.value.devices.map { row ->
                    if (row.lastReceivedEpochMs != null && now - (lastSeen[row.device.address] ?: 0) > 30_000)
                        row.copy(status = "Sin recepción reciente · última lectura conservada") else row
                })
                handler.postDelayed(this, 5_000)
            }
        }
    }

    init { refreshConfiguration(); refreshHistory() }

    suspend fun refreshStoredHistory() = withContext(Dispatchers.IO) {
        val devices = state.value.devices.map { it.device }
        for (device in devices) {
            val saved = runCatching { VictronBluetoothHistoryStore(context, vehicleId, device).refreshInventorySummary() }
                .onFailure { failure("refresh_history_inventory", it, device.address) }.getOrNull() ?: continue
            synchronized(this@VictronRuntime) {
                updateDevice(device.address) { row ->
                    if (row.historyBusy || (row.historyProgress?.updatedEpochMs ?: 0) > saved.updatedEpochMs) row
                    else {
                        val restored = if (saved.phase in setOf("connecting", "identifying", "statistics", "trends"))
                            saved.copy(phase = "paused", detail = "Descarga anterior interrumpida; se retomará cuando el equipo esté cerca") else saved
                        row.copy(historyProgress = restored, historySamples = restored.storedSamples, historyStatus = restored.detail,
                            lastHistorySyncEpochMs = restored.completedEpochMs)
                    }
                }
            }
        }
    }

    @Synchronized fun refreshHistory() {
        mutableState.value = state.value.copy(historyImports = VictronHistoryStore(context, vehicleId).list())
    }

    @Synchronized fun start() {
        if (running) return
        refreshConfiguration()
        if (!state.value.enabled || state.value.devices.isEmpty()) return
        running = true
        nextScanAttemptMs = 0L
        history.start(state.value.devices.map { it.device })
        handler.post(tick)
    }
    @Synchronized fun stop() {
        running = false
        history.stop()
        handler.removeCallbacks(tick)
        stopScan()
        mutableState.value = mutableState.value.copy(message = "Recepción detenida", devices = state.value.devices.map { row ->
            row.copy(historyBusy = false, historyStatus = if (row.historyBusy) "Descarga pausada; los bloques guardados se conservan" else row.historyStatus,
                historyProgress = if (row.historyBusy) row.historyProgress?.copy(phase = "paused") else row.historyProgress)
        })
    }
    @Synchronized fun setEnabled(value: Boolean) {
        mutateConfiguration { it.setEnabled(value) }
    }
    @Synchronized fun saveDevice(address: String, name: String, kind: VictronDeviceKind, keyHex: String) {
        mutateConfiguration { it.saveDevice(address, name, kind, keyHex) }
    }
    @Synchronized fun removeDevice(address: String) {
        mutateConfiguration { it.removeDevice(address) }
    }
    @Synchronized fun retryHistory() {
        history.stop()
        nextScanAttemptMs = 0L
        if (running && state.value.enabled) history.start(state.value.devices.map { it.device })
    }
    private fun mutateConfiguration(action: (VictronConfigurationStore) -> Unit) {
        val store = configuration ?: run {
            mutableState.value = mutableState.value.copy(message = "No se puede abrir la configuración cifrada de Victron")
            return
        }
        try { action(store) }
        catch (error: IllegalArgumentException) {
            failure("validate_configuration", error)
            mutableState.value = mutableState.value.copy(message = error.message ?: "Configuración no válida")
            return
        } catch (error: Exception) {
            failure("save_configuration", error)
            mutableState.value = mutableState.value.copy(message = "No se ha podido guardar la configuración cifrada")
            return
        }
        stop()
        previousPackets.clear(); lastSeen.clear(); invalidKeys.clear()
        refreshConfiguration(clearReadings = true)
        if (state.value.enabled) start()
    }
    private fun refreshConfiguration(clearReadings: Boolean = false) {
        val store = configuration
        if (store == null) {
            mutableState.value = VictronState(vehicleId, message = "No se puede abrir la configuración cifrada de Victron; se conserva el archivo")
            return
        }
        val old = if (clearReadings) emptyList() else state.value.devices
        val devices = store.devices().map { device -> old.firstOrNull { it.device == device } ?: VictronDeviceState(device).let { row ->
            val saved = runCatching { VictronBluetoothHistoryStore(context, vehicleId, device).summary() }
                .onFailure { failure("restore_history_summary", it, device.address) }.getOrNull()
            if (saved == null) row else row.copy(historyStatus = saved.detail, historySamples = saved.storedSamples, historyProgress = saved,
                lastHistorySyncEpochMs = saved.completedEpochMs)
        } }
        mutableState.value = state.value.copy(enabled = store.enabled(), devices = devices,
            message = when {
                devices.isEmpty() -> "Añade SmartShunt o SmartSolar para sincronizar su histórico"
                !store.enabled() -> "Recepción de energía desactivada"
                else -> "Histórico automático y recepción de tus equipos preparados"
            })
    }
    private fun canScan(): Boolean = context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }
            .onFailure { failure("read_bluetooth_state", it) }.getOrDefault(false)

    private fun beginScan() {
        if (!canScan()) return
        val receiver = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        val token = ++generation
        val receiverCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = receive(token, result)
            override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { receive(token, it) } }
            override fun onScanFailed(errorCode: Int) {
                synchronized(this@VictronRuntime) {
                    if (generation != token) return
                    scanner = null; callback = null
                    nextScanAttemptMs = SystemClock.elapsedRealtime() + 30_000
                    AppDebugLog.record(context, "victron_scan_failed", "Android rechazó el escaneo BLE", data = JSONObject()
                        .put("component", "VictronRuntime").put("operation", "start_scan").put("vehicle_id", vehicleId).put("error_code", errorCode))
                    mutableState.value = state.value.copy(scanning = false, message = "Android no inicia la recepción BLE (código $errorCode); se reintentará")
                }
            }
        }
        try {
            val filters = state.value.devices.map { ScanFilter.Builder().setDeviceAddress(it.device.address)
                .setManufacturerData(VictronAdvertisement.MANUFACTURER_ID, byteArrayOf(0x10), byteArrayOf(0xff.toByte())).build() }
            scanner = receiver; callback = receiverCallback
            receiver.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), receiverCallback)
            mutableState.value = state.value.copy(scanning = true, message = "Recibiendo energía por Bluetooth")
        } catch (error: Exception) {
            failure("start_scan", error)
            scanner = null; callback = null
            nextScanAttemptMs = SystemClock.elapsedRealtime() + 30_000
            mutableState.value = state.value.copy(scanning = false, message = "No se puede iniciar Bluetooth; revisa permisos y conexión")
        }
    }
    private fun stopScan() {
        generation++
        callback?.let { cb -> runCatching { scanner?.stopScan(cb) }.onFailure { failure("stop_scan", it) } }
        callback = null; scanner = null
        mutableState.value = state.value.copy(scanning = false)
    }
    @Synchronized private fun receive(token: Long, result: ScanResult) {
        if (!running || generation != token) return
        val address = runCatching { normalizeBluetoothAddress(result.device.address) }
            .onFailure { failure("read_device_address", it) }.getOrNull() ?: return
        val device = state.value.devices.firstOrNull { it.device.address == address }?.device ?: return
        if (address in invalidKeys) return
        val bytes = result.scanRecord?.getManufacturerSpecificData(VictronAdvertisement.MANUFACTURER_ID) ?: return
        val key = runCatching { configuration?.readKey(address) }
            .onFailure { failure("read_advertising_key", it, address) }.getOrNull() ?: return
        try {
            if (bytes.size >= 8 && bytes[0].toInt() == 0x10 && bytes[7] != key[0]) {
                invalidKeys.add(address)
                updateDevice(address) { it.copy(status = "Clave no coincidente; vuelve a copiarla desde VictronConnect") }
                return
            }
            val decoded = VictronAdvertisement.decode(VictronAdvertisement.MANUFACTURER_ID, bytes, key)
            if (decoded == null || decoded.kind != device.kind) {
                updateDevice(address) { it.copy(status = "Anuncio incompleto o tipo distinto al configurado") }
                return
            }
            val now = System.currentTimeMillis()
            lastSeen[address] = SystemClock.elapsedRealtime()
            if (previousPackets[address]?.contentEquals(bytes) == true) {
                updateDevice(address) { it.copy(status = "Recibiendo", lastReceivedEpochMs = now) }
                return
            }
            val reading = VictronReading(device, now, result.rssi, decoded)
            readings.append(reading)
            previousPackets[address] = bytes.copyOf()
            updateDevice(address) { it.copy(reading = reading, status = "Recibiendo", lastReceivedEpochMs = now) }
            runCatching { onReading(vehicleId, reading) }.onFailure { failure("publish_reading", it, address) }
        } catch (error: Exception) {
            failure("decode_or_persist_reading", error, address)
            updateDevice(address) { it.copy(status = "No se ha podido guardar o interpretar la lectura") }
        } finally { key.fill(0) }
    }
    private fun failure(operation: String, error: Throwable, address: String? = null) {
        AppDebugLog.record(context, "victron_failure", "Victron: $operation", error, JSONObject()
            .put("component", "VictronRuntime").put("vehicle_id", vehicleId).put("device_address", address).put("operation", operation))
    }
    private fun updateDevice(address: String, action: (VictronDeviceState) -> VictronDeviceState) {
        mutableState.value = state.value.copy(devices = state.value.devices.map { if (it.device.address == address) action(it) else it })
    }
}
