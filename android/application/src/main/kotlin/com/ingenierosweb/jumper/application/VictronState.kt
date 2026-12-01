package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.VictronDevice
import com.ingenierosweb.jumper.domain.VictronReading

data class VictronDeviceState(
    val device: VictronDevice,
    val reading: VictronReading? = null,
    val status: String = "Sin datos recibidos",
    val lastReceivedEpochMs: Long? = null,
    val historyBusy: Boolean = false,
    val historyStatus: String = "Histórico pendiente de conexión",
    val historySamples: Long = 0,
    val lastHistorySyncEpochMs: Long? = null,
    val historyProgress: VictronHistoryDownloadProgress? = null,
)

data class VictronState(
    val vehicleId: String,
    val enabled: Boolean = false,
    val scanning: Boolean = false,
    val message: String = "Añade tus equipos para activar la sincronización automática",
    val devices: List<VictronDeviceState> = emptyList(),
    val historyImports: List<VictronHistorySummary> = emptyList(),
)
