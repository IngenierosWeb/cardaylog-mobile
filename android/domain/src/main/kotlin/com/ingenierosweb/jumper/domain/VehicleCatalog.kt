package com.ingenierosweb.jumper.domain

import java.text.Normalizer
import java.util.Locale

/** A curated typing aid, never evidence of ECU compatibility or model-year availability. */
object VehicleCatalog {
    private val modelsByMake = linkedMapOf(
        "Citroën" to listOf("Berlingo", "Jumpy", "Jumper"),
        "Fiat" to listOf("Doblò", "Scudo", "Talento", "Ducato"),
        "Ford" to listOf("Fiesta", "Transit Courier", "Transit Connect", "Transit Custom", "Transit"),
        "Iveco" to listOf("Daily"),
        "MAN" to listOf("TGE"),
        "Mercedes-Benz" to listOf("Citan", "Vito", "Sprinter"),
        "Nissan" to listOf("NV200", "NV300", "NV400", "Primastar", "Interstar"),
        "Opel" to listOf("Combo", "Vivaro", "Movano"),
        "Peugeot" to listOf("Partner", "Expert", "Boxer"),
        "Renault" to listOf("Kangoo", "Trafic", "Master"),
        "Toyota" to listOf("Proace City", "Proace", "Proace Max"),
        "Volkswagen" to listOf("Caddy", "Transporter", "Crafter", "LT"),
    )

    fun makes(query: String): List<String> = suggestions(modelsByMake.keys.toList(), query)

    fun models(make: String, query: String): List<String> {
        val entry = modelsByMake.entries.firstOrNull { normalize(it.key) == normalize(make) } ?: return emptyList()
        return suggestions(entry.value, query)
    }

    fun years(query: String, currentYear: Int): List<String> =
        (currentYear downTo 1886).map(Int::toString).filter { it.startsWith(query.trim()) }

    private fun suggestions(options: List<String>, query: String): List<String> =
        options.filter { normalize(it).contains(normalize(query)) }

    private fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
}
