package com.ingenierosweb.jumper.domain

import java.util.Locale

data class ModuleHistoryTarget(val id: String, val label: String = id)

data class ModuleHistoryRead(val command: String, val status: FaultStatus,
    val identityFields: Map<String, String> = emptyMap(), val faultCount: Int? = null,
    val codes: List<FaultCode> = emptyList(), val message: String = "",
    val negativeResponseCode: Int? = null, val rawResponse: String = "", val ecuResponded: Boolean = false)

data class ModuleHistoryResult(val target: ModuleHistoryTarget, val reads: List<ModuleHistoryRead>) {
    private val diagnosticReads: List<ModuleHistoryRead> get() = reads.filterNot { it.command.startsWith("AT") }
    private val counts: List<Int> get() = diagnosticReads.filter { it.status == FaultStatus.OK }.mapNotNull { it.faultCount }
    val ecuResponded: Boolean get() = reads.any { it.ecuResponded }
    val identityFields: Map<String, String> get() = reads.filter { it.status == FaultStatus.OK }.flatMap { it.identityFields.entries }.associate { it.toPair() }
    val faultCount: Int? get() = counts.distinct().singleOrNull()
    val codes: List<FaultCode> get() = reads.filter { it.status == FaultStatus.OK }.flatMap { it.codes }.distinctBy { it.rawDtc }
    val status: FaultStatus get() = when {
        counts.distinct().size > 1 -> FaultStatus.ERROR
        reads.any { it.status == FaultStatus.ERROR } -> FaultStatus.ERROR
        reads.any { it.command.startsWith("AT") && it.status == FaultStatus.UNSUPPORTED } -> FaultStatus.UNSUPPORTED
        diagnosticReads.isEmpty() -> FaultStatus.NO_DATA
        diagnosticReads.any { it.status == FaultStatus.OK } -> FaultStatus.OK
        diagnosticReads.all { it.status == FaultStatus.UNSUPPORTED } -> FaultStatus.UNSUPPORTED
        else -> FaultStatus.NO_DATA
    }
}

data class ModuleHistoryReport(val utc: String, val modules: List<ModuleHistoryResult>)

