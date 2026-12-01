package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.VictronDeviceKind

data class VictronHistoryTarget(val vehicleId: String, val vehicleName: String, val equipmentName: String, val kind: VictronDeviceKind)
data class VictronHistorySummary(val id: String, val kind: VictronDeviceKind, val equipmentName: String, val fileName: String,
    val rowCount: Int, val importedEpochMs: Long, val sha256: String)
data class VictronHistoryPreview(val fileName: String, val byteCount: Int, val rowCount: Int, val charset: String,
    val delimiter: String, val sampleRows: List<List<String>>)
enum class VictronHistoryImportPhase { SELECTING, READING, READY, SAVING, DONE, ERROR }
data class VictronHistoryImportState(val target: VictronHistoryTarget? = null,
    val phase: VictronHistoryImportPhase = VictronHistoryImportPhase.SELECTING,
    val preview: VictronHistoryPreview? = null, val message: String? = null)
data class VictronHistoryImportResult(val sha256: String, val duplicate: Boolean, val rowCount: Int)
