package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.util.AtomicFile
import com.ingenierosweb.jumper.application.ParkedFuelRepository
import com.ingenierosweb.jumper.domain.*
import org.json.JSONObject
import java.io.File
import java.time.Instant
import kotlin.math.abs

/** Saves stable tank anchors independently of journeys, including the odometer and UTC clock. */
class ParkedFuelPersistence(context: Context, private val diagnostics: DiagnosticStore) : ParkedFuelRepository {
    private val directory = File(context.filesDir, "diagnostics").apply { mkdirs() }
    private val file = AtomicFile(File(directory, "parked-fuel.json"))
    private val history = File(directory, "parked-fuel-history.jsonl")
    private var previous: ParkedFuelSnapshot? = null
    private var unreadable = false

    @Synchronized override fun load(): ParkedFuelSnapshot? {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        return runCatching {
            val json = file.openRead().bufferedReader().use { JSONObject(it.readText()) }
            require(json.getInt("schema_version") == 1)
            val change = json.optJSONObject("last_change")?.let { value ->
                val from = point(value.getJSONObject("from"))
                val to = point(value.getJSONObject("to"))
                val liters = value.getDouble("liters")
                require(Instant.parse(to.utc) > Instant.parse(from.utc) && from.capacityLiters == to.capacityLiters)
                require(abs(to.odometerKm - from.odometerKm) <= 0.100001)
                require(from.percent - to.percent >= 2.0 - 0.000001)
                require(liters.isFinite() && abs(liters - from.capacityLiters * (from.percent - to.percent) / 100.0) < 0.000001)
                ParkedFuelChange(from, to, liters)
            }
            ParkedFuelSnapshot(json.optJSONObject("baseline")?.let(::point), change,
                "Esperando una nueva lectura estable del vehículo").also { previous = it }
        }.getOrElse {
            unreadable = true
            diagnostics.event("parked_fuel_read_failed", "Se conserva el archivo original; comparación en parado desactivada", it)
            null
        }
    }

    @Synchronized override fun save(snapshot: ParkedFuelSnapshot) {
        check(!unreadable) { "No se sobrescribe el registro de consumo en parado que no pudo leerse" }
        val json = JSONObject().put("schema_version", 1).put("status", snapshot.status)
            .put("baseline", snapshot.baseline?.let(::encode)).put("last_change", snapshot.lastChange?.let(::encode))
        val output = file.startWrite()
        try { output.write(json.toString(2).toByteArray()); file.finishWrite(output) }
        catch (error: Throwable) { file.failWrite(output); throw error }
        val change = snapshot.lastChange
        if (change != null && change != previous?.lastChange) {
            history.appendText(encode(change).put("kind", "parked_tank_drop").toString() + "\n")
            diagnostics.event("parked_tank_drop", encode(change).toString())
        }
        previous = snapshot
    }

    private fun point(json: JSONObject): ParkedFuelPoint {
        val value = ParkedFuelPoint(json.getDouble("percent"), json.getDouble("odometer_km"), json.getString("utc"), json.getDouble("capacity_liters"))
        require(value.percent.isFinite() && value.percent in 0.0..100.0)
        require(value.odometerKm.isFinite() && value.odometerKm >= 0)
        require(value.capacityLiters.isFinite() && value.capacityLiters in 1.0..500.0)
        Instant.parse(value.utc)
        return value
    }
    private fun encode(point: ParkedFuelPoint) = JSONObject().put("percent", point.percent)
        .put("odometer_km", point.odometerKm).put("utc", point.utc).put("capacity_liters", point.capacityLiters)
    private fun encode(change: ParkedFuelChange) = JSONObject().put("from", encode(change.from))
        .put("to", encode(change.to)).put("liters", change.liters).put("cause", "unconfirmed")
}
