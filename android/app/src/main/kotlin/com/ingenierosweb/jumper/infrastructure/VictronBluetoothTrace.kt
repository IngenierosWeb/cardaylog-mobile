package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import com.ingenierosweb.jumper.domain.VictronDevice
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

/** Protocol stages and lengths only: never PINs, advertising keys or raw pairing traffic. */
class VictronBluetoothTrace(private val context: Context, private val vehicleId: String, device: VictronDevice) {
    private val address = normalizeBluetoothAddress(device.address)
    private val directory = File(context.filesDir, "diagnostics/victron/bluetooth/${address.replace(":", "")}/transport")
    init { require(address.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}"))) }
    @Synchronized fun record(event: String, detail: String) {
        runCatching {
            directory.mkdirs()
            val now = Instant.now()
            val day = now.atZone(ZoneOffset.UTC).toLocalDate()
            val line = DiagnosticRedaction.json(JSONObject().put("schema_version", 1).put("vehicle_id", vehicleId).put("address", address)
                .put("epoch_ms", now.toEpochMilli()).put("event", event).put("detail", detail))
            File(directory, "$day.jsonl").appendText(line.toString() + "\n", Charsets.UTF_8)
            DiagnosticChanges.changed()
        }.onFailure { error -> failure("persist_transport_trace", error) }
    }

    fun failure(operation: String, error: Throwable) {
        AppDebugLog.record(context, "victron_failure", "Victron Bluetooth: $operation", error,
            JSONObject().put("component", "VictronBluetoothTrace").put("vehicle_id", vehicleId)
                .put("device_address", address).put("operation", operation))
    }
}
