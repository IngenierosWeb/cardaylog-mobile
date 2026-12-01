package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.LiveEcuInventory
import org.json.JSONArray
import org.json.JSONObject

/** Persist capabilities only: elapsed clocks and live samples cannot survive a new session. */
internal object LiveEcuInventoryJson {
    fun encode(inventory: List<LiveEcuInventory>, vin: String, utc: String): JSONObject = JSONObject()
        .put("vin", vin).put("utc", utc)
        .put("ecus", JSONArray(inventory.map { ecu ->
            JSONObject().put("ecu", ecu.ecu)
                .put("supported_commands", JSONArray(ecu.supportedCommands.sorted()))
                .put("observed_commands", JSONArray(ecu.observedCommands.sorted()))
        }))

    fun decode(json: JSONObject, expectedVin: String): List<LiveEcuInventory> {
        require(json.getString("vin") == expectedVin) { "El inventario pertenece a otro VIN" }
        val rows = json.getJSONArray("ecus")
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            LiveEcuInventory(
                ecu = row.getString("ecu"),
                supportedCommands = strings(row.getJSONArray("supported_commands")),
                observedCommands = strings(row.getJSONArray("observed_commands")),
                firstSeenElapsedMs = 0,
                lastSeenElapsedMs = 0
            )
        }
    }

    private fun strings(array: JSONArray): Set<String> = (0 until array.length()).map { array.getString(it) }.toSet()
}
