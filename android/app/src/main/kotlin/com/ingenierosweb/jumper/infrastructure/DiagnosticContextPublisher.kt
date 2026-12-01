package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.ingenierosweb.jumper.JumperApplication
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

/** Context follows the process and foreground services, even when no Activity is visible. */
class DiagnosticContextPublisher(private val application: JumperApplication) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            while (isActive) {
                runCatching { publish() }.onFailure { AppDebugLog.record(application, "context_snapshot_failed", "No se pudo guardar el contexto actual", it) }
                delay(5000)
            }
        }
    }
    suspend fun stop() {
        val previous = job ?: return
        previous.cancelAndJoin()
        job = null
        // One terminal snapshot describes the real idle transition; no idle timer is left.
        runCatching { publish() }
    }
    private fun publish() {
        val repository = application.repository
        val (store, state) = repository.diagnosticSnapshot()
        val network = application.getSystemService(ConnectivityManager::class.java)
        val capabilities = network.activeNetwork?.let(network::getNetworkCapabilities)
        val environment = AndroidBackgroundReadiness.collect(application, state)
        val energy = state.activeVehicle?.takeIf { it.victronPresence != com.ingenierosweb.jumper.domain.EquipmentPresence.ABSENT }?.id?.let { runCatching { application.energy.runtime(it).state.value }.getOrNull() }
        val snapshot = RuntimeContextJson.encode(state, environment, application.cloud.state.value, energy)
            .put("recording", state.recording).put("session_id", state.sessionId)
            .put("duration_seconds", state.durationSeconds).put("liters", state.liters)
            .put("fuel_covered_seconds", state.fuelCoveredSeconds).put("distance_km", state.distanceKm)
            .put("ecu_distance", TripJson.distance(state.ecuDistance)).put("gps_covered_seconds", state.terrain.distanceCoveredSeconds)
            .put("fuel_selection_status", state.fuelSelectionStatus)
            .put("reading_sources", JSONObject(state.readingSources))
            .put("connection_phase", state.connectionStatus.phase.name).put("connection_detail", state.connectionStatus.detail)
            .put("network", JSONObject().put("available", capabilities != null)
                .put("validated", capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
                .put("metered", network.isActiveNetworkMetered))
        // Upload progress must not create new data which itself triggers another upload.
        snapshot.optJSONObject("cloud_archive")?.let { archive ->
            for (key in listOf("running", "files_pending", "last_success_ms", "detail")) archive.remove(key)
        }
        // Only a compact reference is repeated on logcat/error rows; full context has its own journal.
        AppDebugLog.setContext(JSONObject().put("utc", snapshot.getString("utc")).put("vehicle_id", state.activeVehicle?.id)
            .put("session_id", state.sessionId).put("connection_phase", state.connectionStatus.phase.name)
            .put("identity_confirmed", state.identityConfirmed).put("fuel_source", state.readingSources["fuel"]))
        DiagnosticJournal.snapshot(File(application.filesDir, "app-diagnostics/runtime-context-latest.json"), snapshot)
        repository.inVehicleContext(state.activeVehicle?.id, store) { store.saveRuntimeContext(snapshot) }
    }
}
