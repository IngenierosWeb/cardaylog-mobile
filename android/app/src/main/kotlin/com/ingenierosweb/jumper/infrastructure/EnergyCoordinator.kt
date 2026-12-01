package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.ingenierosweb.jumper.domain.EquipmentPresence
import org.json.JSONObject
import org.json.JSONArray
import java.io.File

/** Only the selected vehicle may receive energy data; stored namespaces remain independent. */
class EnergyCoordinator(private val context: Context, private val repository: AppRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val actualReception = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val lastActualData: kotlinx.coroutines.flow.StateFlow<Long> = actualReception
    private var receptionOwner: String? = null
    @Synchronized private fun selectedReceptionOwner(): String? {
        val selectedId = automaticVehicle()?.id
        if (receptionOwner != selectedId) {
            receptionOwner = selectedId
            actualReception.value = 0L
        }
        return selectedId
    }
    @Synchronized private fun received(vehicleId: String) {
        if (selectedReceptionOwner() == vehicleId) actualReception.value = android.os.SystemClock.elapsedRealtime()
    }
    private val runtimes = ConcurrentHashMap<String, VictronRuntime>()
    init {
        scope.launch {
            repository.state.map { it.activeVehicle?.let { vehicle -> vehicle.id to vehicle.victronPresence } }
                .distinctUntilChanged().collect { stopOutsideSelection() }
        }
    }

    internal fun automaticVehicle() = repository.activeVehicle?.takeIf { it.victronPresence != EquipmentPresence.ABSENT }

    private fun stopOutsideSelection() {
        val selectedId = selectedReceptionOwner()
        runtimes.filterKeys { it != selectedId }.values.forEach { it.stop() }
    }

    fun runtime(vehicleId: String): VictronRuntime {
        requireNotNull(repository.vehicles.get(vehicleId)) { "Selecciona un vehículo guardado antes de añadir equipos" }
        return runtimes.computeIfAbsent(vehicleId) {
            val vehicleContext = repository.vehicles.storageContext(it)
            VictronRuntime(vehicleContext, it, onReading = { _, _ -> received(it) }, onHistoryBlockPersisted = { received(it) }, onHistoryPersisted = { CloudArchiveRuntime.get(context).sendNow() }).also { runtime ->
                scope.launch {
                    runtime.refreshStoredHistory()
                    runtime.state.collect { state ->
                        runCatching {
                            val json = JSONObject().put("vehicle_id", state.vehicleId).put("enabled", state.enabled)
                                .put("scanning", state.scanning).put("detail", state.message)
                                .put("devices", JSONArray(state.devices.map { row -> JSONObject()
                                    .put("address", row.device.address).put("name", row.device.name)
                                    .put("kind", row.device.kind.name).put("status", row.status)
                                    .put("history_busy", row.historyBusy).put("history_status", row.historyStatus)
                                    .put("history_samples", row.historySamples).put("last_history_sync_ms", row.lastHistorySyncEpochMs)
                                    .put("last_received_ms", row.lastReceivedEpochMs) }))
                            val file = AtomicFile(File(vehicleContext.filesDir, "diagnostics/victron/receiver-status.json").apply { parentFile!!.mkdirs() })
                            val output = file.startWrite()
                            try { output.write(json.toString().toByteArray()); file.finishWrite(output) }
                            catch (error: Throwable) { file.failWrite(output); throw error }
                        }.onFailure { error -> AppDebugLog.record(vehicleContext, "victron_failure", "No se pudo conservar el estado del receptor", error,
                            JSONObject().put("component", "EnergyCoordinator").put("vehicle_id", state.vehicleId).put("operation", "persist_receiver_status")) }
                    }
                }
            }
        }
    }

    fun enabled(): List<VictronRuntime> {
        stopOutsideSelection()
        val vehicle = automaticVehicle() ?: return emptyList()
        val selected = runtime(vehicle.id)
        return listOf(selected).filter { it.state.value.enabled && it.state.value.devices.isNotEmpty() }
    }

    fun stopAll() = runtimes.values.forEach { it.stop() }
}
