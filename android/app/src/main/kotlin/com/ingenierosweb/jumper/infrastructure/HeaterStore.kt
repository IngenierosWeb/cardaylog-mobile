package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.util.AtomicFile
import com.ingenierosweb.jumper.application.HeaterRepository
import com.ingenierosweb.jumper.domain.HeaterFuelSource
import com.ingenierosweb.jumper.domain.HeaterUsage
import com.ingenierosweb.jumper.domain.HeaterUsageEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Keeps the prices, sources and reference rates frozen at the time of each entry. */
class HeaterStore(context: Context) : HeaterRepository {
    private val file = AtomicFile(File(context.filesDir, "diagnostics/heater-log.json").apply { parentFile?.mkdirs() })

    @Synchronized override fun load(): List<HeaterUsageEntry> {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return emptyList()
        val journal = file.openRead().bufferedReader().use { JSONObject(it.readText()) }
        require(journal.get("schema_version") is Number && journal.getDouble("schema_version") == 1.0) {
            "Formato del diario de calefacción no compatible"
        }
        val rows = journal.getJSONArray("entries")
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            val days = row.get("days_used")
            require(days is Number && days.toDouble().isFinite() && days.toDouble() == days.toInt().toDouble())
            HeaterUsageEntry(
                id = row.requiredString("id"), utc = row.requiredString("utc"), travel = row.requiredString("travel"),
                tripId = row.optionalString("trip_id"), daysUsed = days.toInt(), hours = row.optionalDouble("hours"),
                liters = row.optionalDouble("liters"), source = HeaterFuelSource.valueOf(row.requiredString("source")),
                pricePerLiterEur = row.optionalDouble("price_per_liter_eur"),
                referenceRateLph = row.optionalDouble("reference_rate_lph"), parkedDropKey = row.optionalString("parked_drop_key"),
            )
        }.also(HeaterUsage::validate)
    }

    @Synchronized override fun save(entries: List<HeaterUsageEntry>) {
        // A fresh store must also refuse to replace an unreadable original.
        load()
        HeaterUsage.validate(entries)
        val rows = entries.map { entry ->
            JSONObject().put("id", entry.id).put("utc", entry.utc).put("travel", entry.travel)
                .put("trip_id", entry.tripId ?: JSONObject.NULL).put("days_used", entry.daysUsed)
                .put("hours", entry.hours ?: JSONObject.NULL).put("liters", entry.liters ?: JSONObject.NULL)
                .put("source", entry.source.name).put("price_per_liter_eur", entry.pricePerLiterEur ?: JSONObject.NULL)
                .put("reference_rate_lph", entry.referenceRateLph ?: JSONObject.NULL)
                .put("parked_drop_key", entry.parkedDropKey ?: JSONObject.NULL)
        }
        val journal = JSONObject().put("schema_version", 1).put("entries", JSONArray(rows))
        DiagnosticJournal.snapshot(file.baseFile, journal)
    }

    private fun JSONObject.requiredString(key: String): String = get(key).also { require(it is String) } as String
    private fun JSONObject.optionalString(key: String): String? =
        if (!has(key) || isNull(key)) null else requiredString(key)

    private fun JSONObject.optionalDouble(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        require(get(key) is Number) { "Número no válido: $key" }
        return optDouble(key).also { require(it.isFinite()) { "Número no válido: $key" } }
    }
}
