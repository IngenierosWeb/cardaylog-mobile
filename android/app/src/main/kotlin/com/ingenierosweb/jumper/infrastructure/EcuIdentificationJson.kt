package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.EcuIdentificationField
import com.ingenierosweb.jumper.domain.EcuIdentificationReport
import org.json.JSONArray
import org.json.JSONObject

internal object EcuIdentificationJson {
    fun encode(report: EcuIdentificationReport, vin: String) = JSONObject()
        .put("utc", report.utc).put("vin", vin)
        .put("attempted_commands", JSONArray(report.attemptedCommands))
        .put("fields", JSONArray(report.fields.map { field ->
            JSONObject().put("ecu", field.ecu).put("key", field.key).put("label", field.label)
                .put("value", field.value).put("command", field.command).put("source", field.source)
        }))

    fun decode(json: JSONObject, expectedVin: String): EcuIdentificationReport {
        require(json.getString("vin") == expectedVin) { "La identificación pertenece a otro VIN" }
        val rows = json.getJSONArray("fields")
        val commands = json.getJSONArray("attempted_commands")
        return EcuIdentificationReport(json.getString("utc"), (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            EcuIdentificationField(ecu = row.getString("ecu"), key = row.getString("key"), label = row.getString("label"),
                value = row.getString("value"), command = row.getString("command"), source = row.getString("source"))
        }, (0 until commands.length()).map { commands.getString(it) })
    }
}
