package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.util.AtomicFile
import com.ingenierosweb.jumper.domain.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Files and preferences share the same stable vehicle namespace. */
class VehicleStorageContext(base: Context, private val vehicleId: String) : ContextWrapper(base) {
    init { require(vehicleId.matches(Regex("[A-Za-z0-9-]+"))) }
    override fun getFilesDir(): File = File(baseContext.filesDir, "vehicles/$vehicleId").apply { mkdirs() }
    override fun getCacheDir(): File = File(baseContext.cacheDir, "vehicles/$vehicleId").apply { mkdirs() }
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        baseContext.getSharedPreferences("vehicle_${vehicleId}_$name", mode)
}

class VehicleRegistry(private val context: Context) {
    private val file = AtomicFile(File(context.filesDir, "vehicles.json"))
    private var rows = mutableListOf<Vehicle>()
    var activeId: String? = null
        private set
    var legacyId: String? = null
        private set
    init {
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
            val json = file.openRead().bufferedReader().use { JSONObject(it.readText()) }
            activeId = json.optString("active_id").takeIf { it.isNotBlank() }
            legacyId = json.optString("legacy_id").takeIf { it.isNotBlank() }
            val array = json.getJSONArray("vehicles")
            rows = (0 until array.length()).map { decode(array.getJSONObject(it)) }.toMutableList()
        } else {
            val oldPrefs = context.getSharedPreferences("jumper", Context.MODE_PRIVATE).all
            val hasData = File(context.filesDir, "diagnostics").walkTopDown().any { it.isFile } ||
                oldPrefs.keys.any { it !in setOf("adapter", "auto_start", "monitoring_paused") }
            if (hasData) {
                val old = Vehicle(UUID.randomUUID().toString(), "Jumper (datos anteriores)", owned = true, profile = VehicleProfile.JUMPER_DCU102, heaterPresent = true)
                rows.add(old); legacyId = old.id; activeId = old.id
            }
            persist()
        }
    }
    @Synchronized fun all(): List<Vehicle> = rows.toList()
    @Synchronized fun get(id: String): Vehicle? = rows.firstOrNull { it.id == id }
    @Synchronized fun findByVin(vin: String): Vehicle? = VinIdentity.normalize(vin)?.let { valid -> rows.firstOrNull { it.vin == valid } }
    @Synchronized fun save(value: Vehicle): Vehicle {
        require(value.name.isNotBlank()) { "Indica un nombre para el vehículo" }
        require(value.profile != VehicleProfile.JUMPER_DCU102 || value.protocol == ObdProtocol.KWP_FAST) { "El perfil DCU102 requiere ISO14230 rápida" }
        require(value.profile != VehicleProfile.FORD_FIESTA_2002 || value.protocol == ObdProtocol.CAN11_500) { "El perfil Fiesta requiere CAN 11 bits a 500 kbit/s" }
        val normalized = value.vin?.let { requireNotNull(VinIdentity.normalize(it)) { "VIN no válido" } }
        require(rows.none { it.id != value.id && normalized != null && it.vin == normalized }) { "El VIN ya pertenece a otro vehículo" }
        val saved = value.copy(name = value.name.trim(), vin = normalized,
            heaterPresent = value.heaterPresence == EquipmentPresence.PRESENT ||
                (value.heaterPresence == EquipmentPresence.UNKNOWN && value.heaterPresent))
        rows.removeAll { it.id == saved.id }; rows.add(saved); persist(); return saved
    }
    @Synchronized fun activate(id: String) { requireNotNull(get(id)); activeId = id; persist() }
    fun storageContext(id: String): Context = if (id == legacyId) context else VehicleStorageContext(context, id)
    private fun persist() {
        val json = JSONObject().put("schema_version", 2).put("active_id", activeId).put("legacy_id", legacyId)
            .put("vehicles", JSONArray(rows.map(::encode)))
        val output = file.startWrite()
        try { output.write(json.toString(2).toByteArray()); file.finishWrite(output) }
        catch (error: Throwable) { file.failWrite(output); throw error }
    }
    companion object {
        fun encode(v: Vehicle): JSONObject = JSONObject().put("id", v.id).put("name", v.name).put("vin", v.vin)
            .put("make", v.make).put("model", v.model).put("year", v.year).put("owned", v.owned)
            .put("profile", v.profile.name).put("protocol", v.protocol.name).put("heater_present", v.heaterPresent)
            .put("heater_presence", v.heaterPresence.name).put("victron_presence", v.victronPresence.name)
            .put("heater_fuel_supply", v.heaterFuelSupply.name)
        private fun decode(j: JSONObject) = Vehicle(j.getString("id"), j.getString("name"),
            j.optString("vin").takeIf { it.isNotBlank() }, j.optString("make"), j.optString("model"), j.optString("year"),
            j.optBoolean("owned"), VehicleProfile.valueOf(j.getString("profile")), ObdProtocol.valueOf(j.getString("protocol")), j.optBoolean("heater_present"),
            enumValue(j, "heater_presence", if (j.optBoolean("heater_present")) EquipmentPresence.PRESENT else EquipmentPresence.UNKNOWN),
            enumValue(j, "victron_presence", EquipmentPresence.UNKNOWN), enumValue(j, "heater_fuel_supply", HeaterFuelSupply.UNKNOWN))

        private inline fun <reified T : Enum<T>> enumValue(json: JSONObject, name: String, fallback: T): T =
            enumValues<T>().firstOrNull { it.name == json.optString(name) } ?: fallback
    }
}
