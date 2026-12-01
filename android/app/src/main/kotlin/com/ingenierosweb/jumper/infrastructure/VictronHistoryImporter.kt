package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.domain.VictronCsv
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** App-owned import survives Activity recreation; the selected destination never follows the active tab. */
class VictronHistoryImporter(
    private val contextForVehicle: (String) -> Context?,
    private val onSaved: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(VictronHistoryImportState())
    val state = mutableState.asStateFlow()
    private var generation = 0L
    private var task: Job? = null
    private var prepared: Prepared? = null
    @Volatile private var activeInput: InputStream? = null
    private data class Prepared(val target: VictronHistoryTarget, val name: String, val bytes: ByteArray)

    @Synchronized fun select(target: VictronHistoryTarget): Boolean {
        if (state.value.target != null) return false
        require(target.equipmentName.isNotBlank() && target.equipmentName.length <= 80 && target.equipmentName.none { it.isISOControl() })
        requireNotNull(contextForVehicle(target.vehicleId))
        generation++
        mutableState.value = VictronHistoryImportState(target)
        return true
    }

    fun prepare(target: VictronHistoryTarget, fileName: String, input: () -> InputStream): Job? = prepare(target, { fileName }, input)

    @Synchronized fun prepare(target: VictronHistoryTarget, fileName: () -> String, input: () -> InputStream): Job? {
        if (state.value.target != target || state.value.phase == VictronHistoryImportPhase.SAVING) return null
        task?.cancel()
        val current = ++generation
        prepared = null
        mutableState.value = VictronHistoryImportState(target, VictronHistoryImportPhase.READING)
        return scope.launch {
            try {
                ensureActive()
                val name = fileName().substringAfterLast('/').substringAfterLast('\\').take(180)
                require(name.endsWith(".csv", true) && name.none { it.isISOControl() })
                ensureActive()
                val bytes = input().use { stream ->
                    activeInput = stream
                    try {
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            ensureActive()
                            val count = stream.read(buffer)
                            if (count < 0) break
                            require(output.size().toLong() + count <= VictronCsv.MAX_BYTES)
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    } finally { if (activeInput === stream) activeInput = null }
                }
                ensureActive()
                val table = VictronCsv.parse(bytes)
                ensureActive()
                synchronized(this@VictronHistoryImporter) {
                    if (generation != current) return@synchronized
                    prepared = Prepared(target, name, bytes)
                    mutableState.value = VictronHistoryImportState(target, VictronHistoryImportPhase.READY,
                        VictronHistoryPreview(name, bytes.size, table.rows.size, table.charset, table.delimiter.toString(), table.rows.take(5)))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                synchronized(this@VictronHistoryImporter) {
                    if (generation == current) mutableState.value = VictronHistoryImportState(target, VictronHistoryImportPhase.ERROR,
                        message = "No se pudo leer un CSV de medidas válido. Revisa el archivo, su formato y el límite de 16 MiB. No se ha guardado ni enviado.")
                }
            }
        }.also { task = it }
    }

    @Synchronized fun confirm(): Job? {
        val value = prepared ?: return null
        if (state.value.phase != VictronHistoryImportPhase.READY) return null
        val current = generation
        mutableState.value = state.value.copy(phase = VictronHistoryImportPhase.SAVING)
        return scope.launch {
            try {
                val context = requireNotNull(contextForVehicle(value.target.vehicleId))
                val result = VictronHistoryStore(context, value.target.vehicleId).importCsv(value.bytes, value.name, value.target.equipmentName, value.target.kind) {
                    ensureActive()
                }
                val refreshed = runCatching { onSaved(value.target.vehicleId) }.isSuccess
                synchronized(this@VictronHistoryImporter) {
                    if (generation != current) return@synchronized
                    prepared = null
                    mutableState.value = state.value.copy(phase = VictronHistoryImportPhase.DONE,
                        message = when {
                            result.duplicate -> "Este CSV ya estaba conservado para este equipo. No se ha duplicado."
                            !refreshed -> "CSV conservado en el móvil. Revisa el envío en Diagnóstico → Archivo privado."
                            else -> "CSV conservado. El archivo privado lo enviará si el envío está activado; sin red queda pendiente."
                        })
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                synchronized(this@VictronHistoryImporter) {
                    if (generation == current) mutableState.value = state.value.copy(phase = VictronHistoryImportPhase.ERROR,
                        message = "No se pudo confirmar la importación. Conserva el CSV original y vuelve a intentarlo.")
                }
            }
        }.also { task = it }
    }

    @Synchronized fun cancel() {
        if (state.value.phase == VictronHistoryImportPhase.SAVING) return
        generation++
        task?.cancel(); task = null
        activeInput?.let { stream -> scope.launch { runCatching { stream.close() } } }
        prepared = null
        mutableState.value = VictronHistoryImportState()
    }
}
