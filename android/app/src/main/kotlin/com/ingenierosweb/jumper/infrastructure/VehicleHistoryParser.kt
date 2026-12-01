package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.VehicleHistoryEntry
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

internal object VehicleHistoryParser {
    fun parse(text: String, sourcePath: String, expectedVin: String? = null): List<VehicleHistoryEntry> {
        val root = JSONObject(text.removePrefix("\uFEFF"))
        if (expectedVin != null) {
            val documentVin = root.optJSONObject("vehiculo")?.optString("vin") ?: root.optJSONObject("vehicle")?.optString("vin")
            require(documentVin == expectedVin) { "El historial pertenece a otro vehículo" }
        }
        val directory = sourcePath.substringBeforeLast('/', "")
        fun attachment(path: String) = if (directory.isBlank()) path else "$directory/$path"
        if (root.has("documentos")) {
            val photos = root.optJSONArray("fuentes").objects().associate { it.optString("id") to it.optString("archivo") }
            val providers = root.optJSONArray("proveedores").objects().associate {
                it.optString("id") to it.optString("nombre_comercial").ifBlank { it.optString("nombre") }
            }
            return root.optJSONArray("documentos").objects().distinctBy { it.optString("id") }.map { doc ->
                val count = doc.optBoolean("incluir_en_totales", false)
                val cents = if (!doc.isNull("total_centimos")) doc.getLong("total_centimos")
                    else doc.opt("total_eur")?.takeUnless { it == JSONObject.NULL }?.toString()?.let {
                        BigDecimal(it).movePointRight(2).longValueExact()
                    }
                VehicleHistoryEntry(
                    "mantenimiento:${doc.getString("id")}", doc.text("fecha"),
                    listOf(doc.text("tipo_impreso").replace('_', ' '), providers[doc.text("proveedor_id")].orEmpty()).filter(String::isNotBlank).joinToString(" · "),
                    if (doc.optBoolean("kilometraje_utilizable") && !doc.isNull("kilometraje_impreso")) doc.getLong("kilometraje_impreso") else null,
                    doc.optJSONArray("lineas").objects().map { it.text("descripcion_impresa") }.filter(String::isNotBlank),
                    cents, count,
                    buildList {
                        addAll(doc.optJSONArray("notas").strings())
                        doc.text("motivo_exclusion_kilometraje").takeIf(String::isNotBlank)?.let(::add)
                        if (!count && cents != null) add("Documento complementario: importe excluido del total.")
                    },
                    doc.optJSONArray("fotos_ids").strings().mapNotNull { photos[it]?.takeIf(String::isNotBlank) }.map(::attachment),
                )
            }
        }
        return root.optJSONArray("inspections").objects().mapIndexed { index, inspection ->
            val date = inspection.text("date")
            VehicleHistoryEntry("itv:$date", date, "ITV · ${inspection.text("result")}",
                if (inspection.isNull("km")) null else inspection.getLong("km"),
                inspection.optJSONArray("defects").objects().map { "${it.text("severity")}: ${it.text("description")}" },
                null, false, inspection.optJSONArray("notes").strings(),
                listOf(attachment("${(index + 1).toString().padStart(2, '0')}-itv-$date.jpg"), attachment(inspection.text("photo"))),
            )
        }
    }
    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)
    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }
}

internal fun isVehicleHistoryDocument(name: String): Boolean = name.substringAfterLast('/') in setOf("01-historial-mantenimiento.json", "07-datos-itv.json")

internal fun historyAttachmentMatches(path: String, candidate: String): Boolean =
    candidate == path || candidate.endsWith("/$path") || path.endsWith("/$candidate")
