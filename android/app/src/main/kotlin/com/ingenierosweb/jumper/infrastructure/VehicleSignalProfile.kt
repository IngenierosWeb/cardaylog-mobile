package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.ObdProtocol
import com.ingenierosweb.jumper.domain.ProfileSignal
import com.ingenierosweb.jumper.domain.VinIdentity
import org.json.JSONArray
import org.json.JSONObject

internal class VehicleSignalProfile(val ecu: String, val protocol: ObdProtocol, val signals: List<ProfileSignal>) {
    fun header(): String? {
        if (protocol in setOf(ObdProtocol.KWP_FAST, ObdProtocol.KWP_SLOW))
            return if (ecu.matches(Regex("[0-9A-F]{2}")) && ecu !in setOf("F1", "FF")) "ATSH81${ecu}F1" else null
        if (ecu.startsWith("18DAF1") && ecu.takeLast(2) in setOf("F1", "FF")) return null
        return com.ingenierosweb.jumper.domain.UdsFaultProtocol.requestHeader(ecu, protocol)
    }

    companion object {
        fun parse(json: JSONObject, vin: String, protocol: ObdProtocol): VehicleSignalProfile? {
            if (json.opt("schema_version") != 1 || VinIdentity.normalize(vin) != vin || json.opt("vin") != vin ||
                (json.opt("revision") as? String).isNullOrBlank()) return null
            val operations = json.optJSONObject("operations") ?: return null
            val values = json.optJSONObject("values") ?: return null
            if (values.keys().asSequence().any { values.opt(it) !is String }) return null
            if (operations.length() > 256 || values.length() > 2048 || values.opt("signal.protocol") != protocol.name) return null
            val ecu = values.opt("signal.ecu") as? String ?: return null
            val signals = operations.keys().asSequence().filter { it.startsWith("signal.") }.sorted().mapNotNull { name ->
                val steps = operations.optJSONArray(name) ?: return@mapNotNull null
                if (steps.length() != 1) return@mapNotNull null
                fun field(key: String) = values.opt("$name.$key") as? String
                runCatching {
                    val states = field("states")?.let { encoded ->
                        val list = JSONArray(encoded)
                        require(list.length() in 1..32)
                        (0 until list.length()).map { index ->
                            val item = list.getJSONArray(index)
                            ProfileSignal.State(item.getLong(0), item.getLong(1), item.getDouble(2))
                        }
                    }.orEmpty()
                    ProfileSignal(name.removePrefix("signal."), requireNotNull(field("label")), requireNotNull(field("unit")),
                        steps.get(0) as String, requireNotNull(field("offset")).toInt(), requireNotNull(field("width")).toInt(),
                        (field("signed") ?: "false").toBooleanStrict(), requireNotNull(field("scale")).toDouble(),
                        requireNotNull(field("bias")).toDouble(), states)
                }.getOrNull()
            }.take(96).toList()
            return VehicleSignalProfile(ecu, protocol, signals).takeIf { it.header() != null && signals.isNotEmpty() }
        }
    }
}
