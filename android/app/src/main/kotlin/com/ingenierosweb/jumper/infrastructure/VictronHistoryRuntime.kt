package com.ingenierosweb.jumper.infrastructure

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.domain.VictronDevice
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Automatically services each saved device, retaining partial history while out of range. */
class VictronHistoryRuntime(
    private val context: Context,
    private val vehicleId: String,
    private val onProgress: (VictronDevice, VictronHistoryDownloadProgress, Boolean) -> Unit,
    private val onBlockPersisted: () -> Unit = {},
    private val onPersisted: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null
    private var lastUploadRequest = 0L

    @Synchronized fun start(devices: List<VictronDevice>) {
        if (worker?.isActive == true || devices.isEmpty()) return
        worker = scope.launch {
            val next = mutableMapOf<String, Long>()
            val failures = mutableMapOf<String, Int>()
            while (isActive) {
                for (device in devices) {
                    ensureActive()
                    if (SystemClock.elapsedRealtime() < (next[device.address] ?: 0)) continue
                    if (!canConnect()) {
                        onProgress(device, VictronHistoryDownloadProgress("waiting", "Activa Bluetooth y concede dispositivos cercanos; se reintentará"), false)
                        next[device.address] = SystemClock.elapsedRealtime() + 30_000
                        continue
                    }
                    try {
                        DEVICE_SESSION.withLock { download(device) }
                        failures[device.address] = 0
                        next[device.address] = SystemClock.elapsedRealtime() + 15 * 60_000
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        VictronBluetoothTrace(context, vehicleId, device).failure("download_history", error)
                        val attempt = (failures[device.address] ?: 0) + 1
                        failures[device.address] = attempt
                        val delay = minOf(5 * 60_000L, 30_000L shl minOf(attempt - 1, 4))
                        val detail = (error.message ?: "No se ha podido completar la descarga Bluetooth").take(220)
                        val saved = runCatching { VictronBluetoothHistoryStore(context, vehicleId, device).summary() }
                            .onFailure { VictronBluetoothTrace(context, vehicleId, device).failure("read_history_after_failure", it) }.getOrNull()
                        val progress = (saved ?: VictronHistoryDownloadProgress("retry", detail)).copy(
                            phase = "retry", detail = "$detail · reintento en ${delay / 1000} s")
                        VictronBluetoothTrace(context, vehicleId, device).record("retry", detail)
                        runCatching { VictronBluetoothHistoryStore(context, vehicleId, device).state(progress) }
                            .onFailure { VictronBluetoothTrace(context, vehicleId, device).failure("persist_retry_state", it) }
                        onProgress(device, runCatching { VictronBluetoothHistoryStore(context, vehicleId, device).summary() }
                            .onFailure { VictronBluetoothTrace(context, vehicleId, device).failure("read_retry_summary", it) }.getOrNull() ?: progress, false)
                        next[device.address] = SystemClock.elapsedRealtime() + delay
                    }
                }
                delay(5_000)
            }
        }
    }

    private suspend fun download(device: VictronDevice) {
        val trace = VictronBluetoothTrace(context, vehicleId, device)
        val sink = VictronBluetoothHistoryStore(context, vehicleId, device, onBlockPersisted = onBlockPersisted) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastUploadRequest >= 15_000) { lastUploadRequest = now; onPersisted() }
        }
        val link = VictronAndroidGattLink(context, device.address) { detail ->
            trace.record("connection", detail)
            onProgress(device, VictronHistoryDownloadProgress("connecting", detail), true)
        }
        val session = VictronGattSession(link, trace::record)
        onProgress(device, VictronHistoryDownloadProgress("connecting", "Conectando para descargar el histórico…"), true)
        var primaryFailure: Throwable? = null
        try {
            session.start()
            VictronHistoryDownloader(session, sink).download(device) { progress ->
                onProgress(device, sink.summary() ?: progress, progress.phase !in setOf("complete", "partial", "error"))
            }
            onPersisted()
        } catch (error: Throwable) {
            primaryFailure = error
            throw error
        } finally {
            try { withContext(NonCancellable) { session.close() } }
            catch (closeError: Exception) {
                trace.failure("close_history_session", closeError)
                if (primaryFailure != null) primaryFailure.addSuppressed(closeError) else throw closeError
            }
        }
    }

    private fun canConnect(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }
                .onFailure { error -> AppDebugLog.record(context, "victron_failure", "No se pudo consultar Bluetooth para el histórico", error,
                    JSONObject().put("component", "VictronHistoryRuntime").put("vehicle_id", vehicleId).put("operation", "read_bluetooth_state")) }
                .getOrDefault(false)

    @Synchronized fun stop() { worker?.cancel(); worker = null }
    companion object { private val DEVICE_SESSION = Mutex() }
}
