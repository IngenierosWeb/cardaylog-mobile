package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import com.ingenierosweb.jumper.domain.*
import org.json.JSONObject

/** Lives in the vehicle storage context, never in the adapter preferences. */
class AutomaticFuelStore(context: Context, preferenceName: String = "automatic_fuel") {
    private val diagnosticFile = java.io.File(context.filesDir, "diagnostics/fuel-configuration-latest.json")
    private val preferences = context.getSharedPreferences(preferenceName, Context.MODE_PRIVATE)
    private fun identity(value: FuelConnectionIdentity) = JSONObject().put("vin", value.vin)
        .put("protocol", value.protocol).put("dialect", value.dialect).put("ecu", value.ecu)
        .put("calibration", value.calibration).toString()
    fun engine(value: FuelConnectionIdentity): ConfirmedPetrolEngine? = runCatching {
        if (preferences.getString("engine_identity", null) != identity(value)) return null
        ConfirmedPetrolEngine(preferences.getInt("displacement_cc", 0), preferences.getString("evidence", "").orEmpty())
    }.getOrNull()
    fun confirmEngine(value: FuelConnectionIdentity, engine: ConfirmedPetrolEngine?) {
        require(value.calibration.isNotBlank()) { "Lee una calibración ECU actual antes de confirmar el motor" }
        preferences.edit().remove("method").remove("source_identity")
            .putString("engine_identity", if (engine != null) identity(value) else null)
            .putInt("displacement_cc", engine?.displacementCc ?: 0).putString("evidence", engine?.evidence).remove("configuration").commit().also { check(it) }
        DiagnosticJournal.snapshot(diagnosticFile, JSONObject(identity(value)).put("displacement_cc", engine?.displacementCc)
            .put("engine_evidence", engine?.evidence).put("engine_confirmed", engine != null))
    }
    fun preferred(value: FuelConnectionIdentity): FuelMethod? = runCatching {
        if (preferences.getString("source_identity", null) != identity(value)) return null
        FuelMethod.valueOf(preferences.getString("method", "").orEmpty()).takeIf { it == FuelMethod.DIRECT || engine(value) != null }
    }.getOrNull()
    fun save(value: FuelConnectionIdentity, method: FuelMethod): String {
        require(method == FuelMethod.DIRECT || engine(value) != null)
        val configuration = JSONObject(identity(value)).put("method", method.name)
            .put("displacement_cc", engine(value)?.displacementCc).put("engine_evidence", engine(value)?.evidence)
            .put("volumetric_efficiency", if (method == FuelMethod.MAP) 0.85 else null)
            .put("air_fuel_ratio", if (method != FuelMethod.DIRECT) 14.7 else null)
            .put("fuel_density_g_l", if (method != FuelMethod.DIRECT) 745 else null)
            .put("validation", "5 samples / >=4 s / gap <=5 s; operational stability only")
            .put("polling", "fast each cycle; slow 10 s; adapter voltage 30 s")
            .put("fallback", "validated compatible candidate, otherwise gap")
        preferences.edit().putString("source_identity", identity(value)).putString("method", method.name)
            .putString("configuration", configuration.toString()).commit().also { check(it) }
        DiagnosticJournal.snapshot(diagnosticFile, configuration)
        return configuration.toString()
    }
}
