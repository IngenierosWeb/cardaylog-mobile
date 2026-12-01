package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.BuildConfig
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.BackgroundEnvironment
import com.ingenierosweb.jumper.application.BackgroundReadiness
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** A current diagnostic snapshot; association and permissions never certify vehicle identity. */
object RuntimeContextJson {
    fun encode(state: AppState, environment: BackgroundEnvironment,
        archive: com.ingenierosweb.jumper.application.CloudArchiveState? = null,
        energy: com.ingenierosweb.jumper.application.VictronState? = null): JSONObject {
        val report = BackgroundReadiness.evaluate(environment)
        return JSONObject().put("schema_version", 1).put("utc", Instant.now().toString())
            .put("version", BuildConfig.VERSION_NAME).put("vehicle_id", state.activeVehicle?.id)
            .put("identity_confirmed", state.identityConfirmed)
            .put("selected_protocol", state.activeVehicle?.protocol?.name)
            .put("detected_protocol", state.detectedProtocol?.name)
            .put("protocol_source", state.protocolDetectionSource)
            .put("last_connection_protocol", state.lastConnectionProtocol?.name)
            .put("last_connection_dialect", state.lastConnectionDialect)
            .put("last_connection_utc", state.lastConnectionUtc)
            .put("adapter_identification", state.adapterFirmware)
            .put("adapter_identification_read_utc", state.adapterFirmwareReadUtc)
            .put("background", JSONObject()
                .put("auto_enabled", environment.autoEnabled).put("paused", environment.paused)
                .put("adapter_linked", environment.adapterLinked).put("associated", environment.associated)
                .put("presence_registered", environment.presenceRegistered).put("presence_issue", environment.presenceIssue)
                .put("bluetooth_permission", environment.bluetoothPermission).put("bluetooth_enabled", environment.bluetoothEnabled)
                .put("fine_location", environment.fineLocation).put("background_location", environment.backgroundLocation)
                .put("location_enabled", environment.locationEnabled).put("notifications_enabled", environment.notificationsEnabled)
                .put("battery_unrestricted", environment.batteryUnrestricted)
                .put("requirements_satisfied", report.canObserveInBackground)
                .put("checks", JSONArray(report.checks.map { check -> JSONObject()
                    .put("requirement", check.requirement.name).put("status", check.status.name).put("detail", check.detail) })))
            .put("diagnostic_scope", "EOBD motor/emisiones; fabricante solo con perfil implementado").also { json ->
                archive?.let { a -> json.put("cloud_archive", JSONObject().put("enabled", a.enabled)
                    .put("endpoint_host", runCatching { java.net.URI(a.endpoint).host }.getOrNull())
                    .put("credential_configured", a.tokenPresent).put("running", a.running)
                    .put("files_pending", a.filesPending).put("last_success_ms", a.lastSuccessMs).put("detail", a.detail)) }
                energy?.takeIf { it.vehicleId == state.activeVehicle?.id }?.let { e ->
                    json.put("energy", JSONObject().put("vehicle_id", e.vehicleId).put("enabled", e.enabled)
                        .put("scanning", e.scanning).put("detail", e.message).put("configured_devices", e.devices.size))
                }
            }
    }
}
