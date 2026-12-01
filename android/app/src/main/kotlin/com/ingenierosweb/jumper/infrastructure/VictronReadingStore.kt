package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.util.AtomicFile
import com.ingenierosweb.jumper.domain.VictronReading
import org.json.JSONObject
import java.io.File
import java.time.Instant

class VictronReadingStore(context: Context, private val vehicleId: String) {
    private val directory = File(context.filesDir, "diagnostics/victron").apply { mkdirs() }
    @Synchronized fun append(reading: VictronReading) {
        val json = encode(vehicleId, reading)
        File(directory, "readings.jsonl").appendText(json.toString() + "\n")
        val snapshot = AtomicFile(File(directory, "latest-${reading.device.address.replace(":", "")}.json"))
        val output = snapshot.startWrite()
        try { output.write(json.toString().toByteArray(Charsets.UTF_8)); snapshot.finishWrite(output) }
        catch (error: Throwable) { snapshot.failWrite(output); throw error }
    }
    companion object {
        fun encode(vehicleId: String, reading: VictronReading): JSONObject {
            val m = reading.measurements
            val json = JSONObject().put("schema_version", 2).put("vehicle_id", vehicleId)
                .put("received_utc", Instant.ofEpochMilli(reading.receivedEpochMs).toString())
                .put("received_epoch_ms", reading.receivedEpochMs).put("address", reading.device.address)
                .put("name", reading.device.name).put("kind", reading.device.kind.name).put("rssi_dbm", reading.rssiDbm)
                .put("counter", m.counter).put("model_id", m.modelId).put("source", "victron_instant_readout")
                .put("raw_decoded_payload_hex", m.rawPayloadHex ?: JSONObject.NULL)
                .put("battery_power_w", m.batteryPowerW ?: JSONObject.NULL)
                .put("battery_power_source", "derived_voltage_times_current")
            mapOf("battery_voltage_v" to m.batteryVoltageV, "battery_current_a" to m.batteryCurrentA,
                "state_of_charge_percent" to m.stateOfChargePercent, "consumed_ah" to m.consumedAh,
                "remaining_minutes" to m.remainingMinutes, "alarm_reason" to m.alarmReason,
                "auxiliary_mode" to m.auxiliaryMode, "auxiliary_voltage_v" to m.auxiliaryVoltageV,
                "midpoint_voltage_v" to m.midpointVoltageV, "temperature_c" to m.temperatureC,
                "device_state" to m.deviceState, "charger_error" to m.chargerError,
                "yield_today_kwh" to m.yieldTodayKwh, "solar_power_w" to m.solarPowerW,
                "load_current_a" to m.loadCurrentA).forEach { (key, value) -> json.put(key, value ?: JSONObject.NULL) }
            return json
        }
    }
}
