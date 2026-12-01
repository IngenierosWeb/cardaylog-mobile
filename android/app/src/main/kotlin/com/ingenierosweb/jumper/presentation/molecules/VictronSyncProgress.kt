package com.ingenierosweb.jumper.presentation.molecules

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.*
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** The two durable boundaries stay visible, even while live advertisements keep arriving. */
@Composable fun VictronSyncProgress(row: VictronDeviceState, archive: CloudArchiveState?, transfer: VictronArchiveDeviceProgress?) {
    val history = row.historyProgress
    val complete = history?.phase == "complete"
    val partial = history?.phase == "partial"
    val title = when {
        complete -> "Histórico disponible descargado"
        partial -> "Histórico parcial · faltan tramos"
        row.historyBusy -> "Descargando al móvil"
        history?.phase == "retry" -> "Esperando para reintentar"
        history?.phase == "paused" -> "Descarga pausada"
        history?.phase == "error" -> "Descarga interrumpida"
        else -> "Esperando al equipo"
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (complete) Icons.Outlined.CheckCircle else Icons.Outlined.Download, contentDescription = null,
                tint = if (partial) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("1 · En el móvil", style = MaterialTheme.typography.labelLarge)
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
            if (row.historyBusy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        history?.let { progress ->
            Text("${number(progress.storedSamples)} muestras únicas · ${number(progress.storedBlocks.toLong())} bloques guardados",
                style = MaterialTheme.typography.bodyMedium)
            val active = progress.ranges.lastOrNull { it.phase == "reading" }
            if (row.historyBusy && progress.channelCount > 0) {
                Text("Canal ${progress.channelNumber} de ${progress.channelCount}" +
                    (active?.let { " · ${intervalLabel(it.intervalSeconds)}" } ?: ""), style = MaterialTheme.typography.bodySmall)
                if (active != null && active.expectedSamples > 0) {
                    Text("Tramo actual: ${number(active.savedSamples.toLong())} de ${number(active.expectedSamples.toLong())} muestras revisadas",
                        style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { (active.savedSamples.toFloat() / active.expectedSamples).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Progreso del tramo actual, no del histórico total" })
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            val oldest = progress.oldestEpochMs
            val newest = progress.newestEpochMs
            if (oldest != null && newest != null) {
                Text("Muestras con fecha: ${date(oldest)} — ${date(newest)}",
                    style = MaterialTheme.typography.bodySmall)
                Text("El intervalo puede contener huecos; las muestras sin fecha también se conservan.", style = MaterialTheme.typography.bodySmall)
            } else if (progress.storedSamples > 0) {
                Text("Fechas aún sin referencia fiable del equipo", style = MaterialTheme.typography.bodySmall)
            }
            if (progress.ranges.isNotEmpty()) Disclosure("tramos del histórico") {
                Text("Rangos revisados en esta sincronización; se incluyen los que ya estaban guardados.", style = MaterialTheme.typography.bodySmall)
                progress.ranges.groupBy { it.intervalSeconds }.forEach { (interval, ranges) ->
                    val saved = ranges.sumOf { it.savedSamples.toLong() }
                    val target = ranges.sumOf { it.expectedSamples.toLong() }
                    val status = when {
                        ranges.any { it.phase == "partial" } -> "parcial"
                        ranges.any { it.phase == "reading" } -> "en curso"
                        else -> "revisado"
                    }
                    Text("${intervalLabel(interval)} · ${number(saved)}/${number(target)} muestras · $status",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (!complete) Text(row.historyStatus, style = MaterialTheme.typography.bodySmall)
        row.lastHistorySyncEpochMs?.let { Text("Última revisión del equipo: ${dateTime(it)}", style = MaterialTheme.typography.bodySmall) }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        val newerHistory = transfer != null && (history?.updatedEpochMs ?: 0) > transfer.checkedEpochMs
        val serverTitle = when {
            archive == null -> "Comprobando configuración del servidor"
            !archive.enabled -> "Envío automático desactivado"
            !archive.tokenPresent -> "Servidor pendiente de configurar"
            transfer == null -> "Comprobando archivos del equipo"
            newerHistory -> "Nuevos datos · comprobando envío"
            transfer.history.totalFiles == 0 -> "Sin histórico local para enviar"
            transfer.history.complete -> "Histórico local confirmado en servidor"
            archive.running -> "Subiendo al servidor"
            else -> "Quedan archivos por subir"
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (transfer?.history?.complete == true && !newerHistory) Icons.Outlined.CheckCircle else Icons.Outlined.CloudUpload,
                contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("2 · En el servidor", style = MaterialTheme.typography.labelLarge)
                Text(serverTitle, style = MaterialTheme.typography.titleSmall)
            }
        }
        transfer?.let { server ->
            Text("Histórico: ${server.history.confirmedFiles}/${server.history.totalFiles} archivos confirmados · " +
                "${size(server.history.confirmedBytes)} de ${size(server.history.totalBytes)}", style = MaterialTheme.typography.bodySmall)
            if (server.history.totalBytes > 0 && !newerHistory) LinearProgressIndicator(
                progress = { (server.history.confirmedBytes.toDouble() / server.history.totalBytes).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Archivos del histórico confirmados por el servidor" })
            val freshLive = (row.lastReceivedEpochMs ?: 0) <= server.checkedEpochMs
            Text("Última lectura: " + when {
                server.live.totalFiles == 0 -> "sin datos guardados"
                server.live.complete && freshLive -> "confirmada en servidor"
                else -> "pendiente de envío"
            }, style = MaterialTheme.typography.bodySmall)
            Text("Registro continuo compartido: " + when {
                server.shared.totalFiles == 0 -> "sin datos guardados"
                server.shared.complete && freshLive -> "confirmado en esta revisión"
                else -> "pendiente de actualizar"
            }, style = MaterialTheme.typography.bodySmall)
            Text("Comprobación de envío: ${dateTime(server.checkedEpochMs)}", style = MaterialTheme.typography.bodySmall)
            if (server.history.complete && !newerHistory && !complete) Text("Lo guardado ya está en el servidor; la descarga del equipo sigue sin completar.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (archive != null && (!archive.enabled || transfer?.history?.complete != true || newerHistory))
            Text(archive.detail, style = MaterialTheme.typography.bodySmall)
    }
}

private fun intervalLabel(seconds: Int): String = when {
    seconds % 3600 == 0 -> "Cada ${seconds / 3600} h"
    seconds % 60 == 0 -> "Cada ${seconds / 60} min"
    else -> "Cada $seconds s"
}
private fun number(value: Long) = NumberFormat.getIntegerInstance().format(value)
private fun size(value: Long) = if (value < 1024) "$value B" else "${NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(value / 1024.0)} KiB"
private fun date(value: Long) = DateFormat.getDateInstance(DateFormat.SHORT).format(Date(value))
private fun dateTime(value: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(value))
