package com.ingenierosweb.jumper.application

import java.time.LocalDate

enum class VehicleDocumentCategory(val label: String) {
    INSPECTION("ITV"), WORKSHOP("Taller / factura"), REPORT("Informe"), OTHER("Otros")
}

data class VehicleDocumentDetails(
    val title: String = "",
    val date: String = "",
    val category: VehicleDocumentCategory = VehicleDocumentCategory.OTHER,
)

fun isVehicleDocumentDate(value: String): Boolean =
    Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value) && runCatching { LocalDate.parse(value) }.isSuccess
