package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class FordModuleScanResult(val report: FordModuleReport, val communicationFailure: Exception?)

/** One serialized read-only pass; restoration belongs to the owner of the adapter connection. */
class ReadFordFiestaModules {
    suspend fun execute(
        utc: String,
        onProgress: (FaultScanProgress) -> Unit = {},
        exchange: suspend (target: FordModuleTarget, command: String) -> String,
    ): FordModuleScanResult {
        val results = mutableListOf<FordModuleResult>()
        var failure: Exception? = null
        val targets = FordFiestaModuleProtocol.targets
        var total = targets.sumOf { target -> FordFiestaModuleProtocol.configuration(target).size +
            FordFiestaModuleProtocol.queries(target).sumOf { 1 + FordFiestaModuleProtocol.commandConfiguration(target, it).size } }
        var completed = 0
        suspend fun read(target: FordModuleTarget, command: String, reads: MutableList<FordModuleRead>): Boolean {
            currentCoroutineContext().ensureActive()
            onProgress(FaultScanProgress(completed, total, "Consultando ${target.label} ($command)"))
            for (setup in FordFiestaModuleProtocol.commandConfiguration(target, command)) {
                val configured = FordFiestaModuleProtocol.parse(target, setup, exchange(target, setup))
                completed++
                reads += configured
                if (configured.status != FaultStatus.OK) return false
            }
            reads += FordFiestaModuleProtocol.parse(target, command, exchange(target, command))
            completed++
            return true
        }
        for (target in targets) {
            currentCoroutineContext().ensureActive()
            val reads = mutableListOf<FordModuleRead>()
            if (failure != null) {
                reads += FordModuleRead("", FaultStatus.ERROR, message = "No consultada: se perdió la comunicación con el adaptador.")
                results += FordModuleResult(target, reads)
                continue
            }
            try {
                var configured = true
                for (command in FordFiestaModuleProtocol.configuration(target)) {
                    currentCoroutineContext().ensureActive()
                    onProgress(FaultScanProgress(completed, total, "Preparando ${target.label}"))
                    val raw = exchange(target, command)
                    completed++
                    val response = FordFiestaModuleProtocol.parse(target, command, raw)
                    reads += response
                    if (response.status != FaultStatus.OK) {
                        configured = false
                        break
                    }
                }
                if (configured) for (command in FordFiestaModuleProtocol.queries(target)) {
                    if (!read(target, command, reads)) break
                    if (target.id == "IPC" && FordIpcFaultProtocol.shouldReadSupported(reads.last())) {
                        val fallback = FordIpcFaultProtocol.supportedCommand
                        total += 1 + FordFiestaModuleProtocol.commandConfiguration(target, fallback).size
                        if (!read(target, fallback, reads)) break
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failure = error
                reads += FordModuleRead("", FaultStatus.ERROR, message = "Lectura interrumpida: ${error.message.orEmpty().take(160)}")
            }
            results += FordModuleResult(target, reads.toList())
        }
        onProgress(FaultScanProgress(completed, total, if (failure == null) "Barrido Ford terminado; consulta la cobertura por módulo" else "Barrido Ford interrumpido"))
        return FordModuleScanResult(FordModuleReport(utc, results.toList()), failure)
    }
}
