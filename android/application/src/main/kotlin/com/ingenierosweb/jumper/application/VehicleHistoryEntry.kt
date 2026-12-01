package com.ingenierosweb.jumper.application

/** A document is an event; extra photos never add a second intervention or cost. */
data class VehicleHistoryEntry(
    val id: String,
    val date: String,
    val title: String,
    val kilometers: Long?,
    val work: List<String>,
    val totalCents: Long?,
    val countedInTotal: Boolean,
    val notes: List<String>,
    val attachments: List<String>,
)
