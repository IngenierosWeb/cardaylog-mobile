package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.domain.*
import com.ingenierosweb.jumper.application.ProfileDiagnosticModule
import org.json.JSONObject

internal object VehicleDiagnosticProfile {
    private val moduleKey = Regex("module\\.([A-Za-z0-9_]{1,32})\\.label")
    private val key = Regex("[A-Za-z0-9_]{1,48}")

    fun parse(json: JSONObject, vin: String): List<ProfileDiagnosticModule> {
        if (VinIdentity.normalize(vin) != vin || json.opt("vin") != vin || json.opt("schema_version") != 1 ||
            (json.opt("revision") as? String).isNullOrBlank()) return emptyList()
        val ops = json.optJSONObject("operations") ?: return emptyList()
        val values = json.optJSONObject("values") ?: return emptyList()
        if (ops.length() > 256 || values.length() > 2048) return emptyList()
        val modules = values.keys().asSequence().mapNotNull { moduleKey.matchEntire(it)?.groupValues?.get(1) }.sorted().toList()
        if (modules.size > 16) return emptyList()
        return modules.mapNotNull { id ->
            val module = "module.$id."
            val label = (values.opt(module + "label") as? String)?.takeIf { it.length in 1..96 && it.none(Char::isISOControl) }
                ?: return@mapNotNull null
            val ecu = values.opt(module + "ecu") as? String ?: return@mapNotNull null
            val protocol = ObdProtocol.entries.firstOrNull { it.name == values.opt(module + "protocol") } ?: return@mapNotNull null
            val addr = values.opt(module + "request_ecu") as? String ?: return@mapNotNull null
            val prefix = "diagnostic.$id."
            val names = ops.keys().asSequence().filter { it.startsWith(prefix) && key.matches(it.removePrefix(prefix)) }.sorted().toList()
            if (names.size > 16) return@mapNotNull null
            val reads = names.mapNotNull read@{ name ->
                val steps = ops.optJSONArray(name) ?: return@read null
                if (steps.length() != 1) return@read null
                val command = steps.opt(0) as? String ?: return@read null
                val format = DiagnosticFormat.entries.firstOrNull { it.wireName == values.opt("$name.format") } ?: return@read null
                val field = values.opt("$name.label") as? String ?: return@read null
                runCatching {
                    fun number(suffix: String): Int? = if (values.has(name + suffix)) (values.get(name + suffix) as String).toInt() else null
                    ProfileDiagnosticRead(command, field, format, number(".offset") ?: 0, number(".width"))
                }.getOrNull()
            }
            val setup = ops.optJSONArray(module + "serial_fault_setup")
            val serial = if (protocol == ObdProtocol.ISO9141 && setup?.length() == 8)
                ProfileRoute.forSerialFaultMemory(ecu, addr, List(8) { setup.optString(it) }) else null
            val compatible = reads.filter { (it.format == DiagnosticFormat.SERIAL_DTC) == (serial != null) }
            ProfileDiagnosticModule(ModuleHistoryTarget(id, label), protocol, ecu, addr, compatible,
                directRead = values.opt(module + "direct_read") == "true", serialRoute = serial)
        }
    }
}
