package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import com.ingenierosweb.jumper.application.RefuelRepository
import android.util.AtomicFile
import com.ingenierosweb.jumper.domain.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

/** The journal is independent of trips; snapshots preserve what was recorded at each fill. */
class RefuelStore(context: Context, private val auxiliaryConsumerPresent: Boolean = false,
    private val heaterFuelSupply: HeaterFuelSupply = HeaterFuelSupply.MAIN_TANK) : RefuelRepository {
    private val file = AtomicFile(File(context.filesDir, "diagnostics/refuels.json").apply { parentFile?.mkdirs() })

    @Synchronized override fun load(): List<RefuelEntry> {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return emptyList()
        val journal = file.openRead().bufferedReader().use { JSONObject(it.readText()) }
        check(journal.getInt("schema_version") in 1..2) { "Formato de repostajes no compatible" }
        val array = journal.getJSONArray("entries")
        return (0 until array.length()).map { i ->
            val row = array.getJSONObject(i)
            val observation = row.getJSONObject("observation")
            RefuelEntry(row.getString("id"), row.getString("utc"), row.getDouble("odometer_km"),
                row.getDouble("liters"), row.getBoolean("full"),
                FuelObservation(observation.getDouble("distance_km"), observation.getDouble("ecu_liters"),
                    observation.getDouble("covered_seconds"), observation.getDouble("duration_seconds")),
                if (row.has("price_per_liter_eur") && !row.isNull("price_per_liter_eur")) row.getDouble("price_per_liter_eur") else null,
                row.optString("odometer_source", "manual"),
                if (row.has("odometer_reading_utc") && !row.isNull("odometer_reading_utc")) row.getString("odometer_reading_utc") else null)
        }.also { entries ->
            entries.forEachIndexed { i, entry ->
                check(FuelCalibration.validate(entries.take(i), entry) == null) { "Diario de repostajes no válido" }
            }
        }
    }

    @Synchronized override fun add(odometerKm: Double, liters: Double, full: Boolean, observation: FuelObservation,
        pricePerLiterEur: Double?, odometerSource: String, odometerReadingUtc: String?): List<RefuelEntry> {
        val entries = load()
        val entry = RefuelEntry(UUID.randomUUID().toString(), Instant.now().toString(), odometerKm, liters, full, observation,
            pricePerLiterEur, odometerSource, odometerReadingUtc)
        FuelCalibration.validate(entries, entry)?.let { throw IllegalArgumentException(it) }
        return (entries + entry).also(::save)
    }

    @Synchronized override fun removeLast(): List<RefuelEntry> = load().dropLast(1).also(::save)

    private fun save(entries: List<RefuelEntry>) {
        val status = FuelCalibration.evaluate(entries, auxiliaryConsumerPresent, heaterFuelSupply)
        val rows = entries.map { entry ->
            JSONObject().put("id", entry.id).put("utc", entry.utc).put("odometer_km", entry.odometerKm)
                .put("price_per_liter_eur", entry.pricePerLiterEur).put("total_cost_eur", entry.totalCostEur)
                .put("odometer_source", entry.odometerSource).put("odometer_reading_utc", entry.odometerReadingUtc)
                .put("liters", entry.liters).put("full", entry.full).put("observation", JSONObject()
                    .put("distance_km", entry.observation.distanceKm).put("ecu_liters", entry.observation.ecuLiters)
                    .put("covered_seconds", entry.observation.coveredSeconds).put("duration_seconds", entry.observation.durationSeconds))
        }
        val journal = JSONObject().put("schema_version", 2).put("entries", JSONArray(rows))
            .put("calibration", JSONObject().put("factor", status.factor).put("valid_periods", status.validPeriods)
                .put("real_l_100_km", status.realL100Km).put("message", status.message)
                .put("auxiliary_consumer_present", status.auxiliaryConsumerPresent))
        DiagnosticJournal.snapshot(file.baseFile, journal)
    }
}
