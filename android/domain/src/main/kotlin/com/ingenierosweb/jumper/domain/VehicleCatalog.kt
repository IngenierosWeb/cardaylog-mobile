package com.ingenierosweb.jumper.domain

import java.text.Normalizer
import java.util.Locale

/** A curated typing aid, never evidence of ECU compatibility or model-year availability. */
object VehicleCatalog {
    fun years(query: String, currentYear: Int): List<String> =
        (currentYear downTo 1886).map(Int::toString).filter { it.startsWith(query.trim()) }


}
