package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import com.ingenierosweb.jumper.application.RefuelAttachment
import com.ingenierosweb.jumper.application.VehicleRefuelHistoryEntry
import com.ingenierosweb.jumper.domain.Vehicle
import com.ingenierosweb.jumper.domain.VinIdentity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

internal fun isVehicleRefuelDocument(name: String): Boolean = name.substringAfterLast('/').matches(Regex("[0-9]{2}-repostaje\\.json"))

internal object VehicleRefuelParser {
    fun parse(text: String, sourcePath: String, expectedVin: String): VehicleRefuelHistoryEntry {
        require(text.toByteArray().size <= 1024 * 1024)
        val row = JSONObject(text.removePrefix("\uFEFF"))
        require(row.getInt("schema_version") == 1 && row.getString("type") == "refuel")
        require(row.optString("currency", "EUR") == "EUR")
        val vin = row.getJSONObject("vehicle").getString("vin")
        require(VinIdentity.normalize(vin) == vin && vin == expectedVin) { "El repostaje pertenece a otro vehículo" }
        val id = row.getString("id").also { require(it.matches(Regex("[A-Za-z0-9_-]{1,200}"))) }
        fun number(name: String): Double? = if (!row.has(name) || row.isNull(name)) null else row.getDouble(name).also { require(it.isFinite() && it >= 0) }
        fun cents(name: String): Long? = if (!row.has(name) || row.isNull(name)) null else
            BigDecimal(row.get(name).toString()).movePointRight(2).longValueExact().also { require(it in 0..100_000_000) }
        val date = row.optString("refueled_at_local").takeIf { it.isNotBlank() && it != "null" }
            ?.also { LocalDateTime.parse(it); ZoneId.of(row.getString("timezone")) }
            ?: row.optString("refueled_at").takeIf { it.isNotBlank() && it != "null" }?.also { Instant.parse(it) }
        val full = if (!row.has("full_tank") || row.isNull("full_tank")) null else row.get("full_tank").also { require(it is Boolean) } as Boolean
        val paid = if (row.has("amount_cents") && !row.isNull("amount_cents"))
            BigDecimal(row.get("amount_cents").toString()).longValueExact().also { require(it in 0..100_000_000) } else cents("amount_eur")
        if (paid != null && row.has("amount_eur") && !row.isNull("amount_eur")) require(paid == cents("amount_eur"))
        val parent = sourcePath.substringBeforeLast('/', "")
        require(sourcePath.length <= 1500 && sourcePath.split('/').none { it == "." || it == ".." } && '\\' !in sourcePath)
        fun attachment(name: String, hash: String?): RefuelAttachment {
            require(name.isNotBlank() && name.length <= 200 && name.none { it.isISOControl() } &&
                '/' !in name && '\\' !in name && name != "." && name != "..")
            require(hash == null || hash.matches(Regex("[a-f0-9]{64}")))
            return RefuelAttachment(if (parent.isBlank()) name else "$parent/$name", hash)
        }
        val proof = row.opt("evidence")
        val photos = when (proof) {
            is JSONArray -> (0 until proof.length()).map { proof.getJSONObject(it) }.map { attachment(it.getString("file"), it.optString("sha256").takeIf(String::isNotBlank)) }
            is JSONObject -> listOf(attachment(proof.getString("photo"), proof.optString("photo_sha256").takeIf(String::isNotBlank)))
            else -> emptyList()
        }
        require(photos.size <= 20)
        val notes = row.optJSONArray("notes")?.let { array -> (0 until array.length()).map { array.getString(it).take(4000) }.take(100) }.orEmpty()
        return VehicleRefuelHistoryEntry(id, vin, date, number("odometer_km"), requireNotNull(number("liters")).also { require(it > 0 && it <= 1000) },
            full, paid, number("price_per_liter_eur"), cents("gross_amount_eur"), cents("discount_eur"), number("distance_since_refuel_approx_km"),
            row.optJSONObject("station")?.optString("name")?.take(300), row.optString("fuel_grade").takeIf { it.isNotBlank() && it != "null" }?.take(100),
            notes, photos.distinctBy { it.path }, timeZoneId = row.optString("timezone").takeIf { it.isNotBlank() && it != "null" })
    }
}

/** Verified documentary cache, isolated by selected vehicle, VIN and archive destination/credential scope. */
internal class VehicleRefuelImportStore(private val context: Context) {
    private fun file(vehicle: Vehicle, scope: String): File {
        require(vehicle.id.matches(Regex("[A-Za-z0-9-]+")) && scope.length in 1..256)
        val vin = requireNotNull(vehicle.vin)
        require(VinIdentity.normalize(vin) == vin)
        return File(context.noBackupFilesDir, "vehicle-refuel-history/${vehicle.id}/${cloudHash((scope+"\u0000"+vehicle.vin).toByteArray())}.json")
    }
    @Synchronized fun load(vehicle: Vehicle, scope: String): List<VehicleRefuelHistoryEntry> {
        val file = file(vehicle, scope)
        if (!file.exists() && !File(file.path+".bak").exists()) return emptyList()
        val root = cloudRead(file)
        require(root.getString("vin") == vehicle.vin && root.getString("scope") == scope)
        val rows = root.getJSONArray("documents")
        return (0 until rows.length()).map { rows.getJSONObject(it) }.map { document ->
            val body = document.getString("body")
            require(cloudHash(body.toByteArray()) == document.getString("sha256"))
            VehicleRefuelParser.parse(body, document.getString("path"), requireNotNull(vehicle.vin))
        }.distinctBy { it.id }
    }
    @Synchronized fun merge(vehicle: Vehicle, scope: String, text: String, sourcePath: String, sha256: String): List<VehicleRefuelHistoryEntry> {
        require(cloudHash(text.toByteArray()) == sha256) { "La transcripción no coincide con el original verificado" }
        val entry = VehicleRefuelParser.parse(text, sourcePath, requireNotNull(vehicle.vin))
        val file = file(vehicle, scope)
        load(vehicle, scope) // Validate previous VIN, archive scope and hashes before replacing an entry.
        val previous = if (file.exists() || File(file.path+".bak").exists()) cloudRead(file).getJSONArray("documents") else JSONArray()
        val rows = (0 until previous.length()).map { previous.getJSONObject(it) }.filterNot { it.getString("id") == entry.id }
        require(rows.size < 10_000)
        val document = JSONObject().put("id", entry.id).put("path", sourcePath).put("sha256", sha256).put("body", text)
        cloudWrite(file, JSONObject().put("schema_version", 1).put("vin", vehicle.vin).put("scope", scope).put("documents", JSONArray(rows+document)))
        return load(vehicle, scope)
    }
}
