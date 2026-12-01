package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.*
import org.json.JSONArray
import org.json.JSONObject

internal object ModuleHistoryReportJson {
    fun encode(report: ModuleHistoryReport, vin: String): JSONObject = JSONObject()
        .put("vin", vin).put("utc", report.utc)
        .put("modules", JSONArray(report.modules.map { module ->
            JSONObject().put("target_id", module.target.id).put("target_label", module.target.label).put("reads", JSONArray(module.reads.map { read ->
                JSONObject().put("command", read.command).put("status", read.status.name)
                    .put("identity_fields", JSONObject(read.identityFields)).put("fault_count", read.faultCount)
                    .put("message", read.message).put("negative_response_code", read.negativeResponseCode)
                    .put("raw_response", read.rawResponse).put("ecu_responded", read.ecuResponded)
                    .put("codes", JSONArray(read.codes.map { code ->
                        JSONObject().put("code", code.code).put("ecu", code.ecu).put("description", code.description)
                            .put("raw_dtc", code.rawDtc).put("status_byte", code.statusByte)
                            .put("status_availability", code.statusAvailability).put("source_command", code.sourceCommand)
                            .put("dtc_format", code.dtcFormat)
                    }))
            }))
        }))

    fun decode(json: JSONObject, expectedVin: String): ModuleHistoryReport {
        require(json.getString("vin") == expectedVin) { "El informe pertenece a otro VIN" }
        val modules = json.getJSONArray("modules")
        return ModuleHistoryReport(json.getString("utc"), (0 until modules.length()).map { index ->
            val module = modules.getJSONObject(index)
            val id = module.getString("target_id")
            val target = ModuleHistoryTarget(id, module.optString("target_label", id))
            val reads = module.getJSONArray("reads")
            ModuleHistoryResult(target, (0 until reads.length()).map { readIndex ->
                val read = reads.getJSONObject(readIndex)
                val fields = read.getJSONObject("identity_fields")
                val codes = read.getJSONArray("codes")
                ModuleHistoryRead(command = read.getString("command"), status = FaultStatus.valueOf(read.getString("status")),
                    identityFields = fields.keys().asSequence().associateWith { fields.getString(it) },
                    faultCount = read.optionalInt("fault_count"),
                    codes = (0 until codes.length()).map { codeIndex ->
                        val code = codes.getJSONObject(codeIndex)
                        FaultCode(code.getString("code"), code.getString("ecu"), code.getString("description"),
                            code.optionalString("raw_dtc"), code.optionalInt("status_byte"), code.optionalInt("status_availability"),
                            code.optionalString("source_command"), code.optionalInt("dtc_format"))
                    }, message = read.optString("message"), negativeResponseCode = read.optionalInt("negative_response_code"),
                    rawResponse = read.optString("raw_response"), ecuResponded = read.optBoolean("ecu_responded"))
            })
        })
    }
    private fun JSONObject.optionalInt(key: String): Int? = if (has(key) && !isNull(key)) getInt(key) else null
    private fun JSONObject.optionalString(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null
}
