package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.CloudArchiveState
import com.ingenierosweb.jumper.application.AccountLinkState
import java.text.DateFormat
import java.util.Date

@Composable internal fun ArchiveAccountPanel(archive: CloudArchiveState, link: AccountLinkState,
    start: () -> Unit, open: (String) -> Unit, confirm: () -> Unit, cancel: () -> Unit) {
    val linked = archive.linkedEmail.isNotEmpty()
    val waiting = link.code.isNotEmpty()
    val confirming = link.reviewEmail.isNotEmpty()
    val heading = when {
        linked -> "Cuenta vinculada"
        confirming -> "Confirmar en este móvil"
        waiting -> "Continúa en el navegador"
        else -> "Vincular cuenta de Google"
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(heading, style = MaterialTheme.typography.titleMedium)
            if (linked) {
                Text(archive.linkedEmail)
                ArchiveSyncSummary(archive)
            } else if (confirming) {
                Text(link.reviewEmail, style = MaterialTheme.typography.bodyLarge)
                Text("Al confirmar, este móvil usará esa cuenta para guardar los datos de tus vehículos.")
                Button(onClick = confirm, enabled = !link.busy) { Text("Confirmar cuenta") }
                TextButton(onClick = cancel, enabled = !link.busy) { Text("Descartar solicitud") }
            } else if (waiting) {
                Text("Comprueba que el navegador muestra este mismo código.")
                Text(link.code.chunked(4).joinToString("–"), style = MaterialTheme.typography.headlineSmall)
                Button(onClick = { open(link.code) }) { Text("Abrir navegador") }
                TextButton(onClick = cancel, enabled = !link.busy) { Text("Cancelar solicitud") }
            } else if (archive.endpoint.isEmpty() || archive.endpoint == "https://furgo.ingenierosweb.co") {
                Text(if (archive.tokenPresent) "Asocia tu archivo actual a tu cuenta de Google."
                    else "Guarda los viajes y documentos de este móvil en tu cuenta.")
                Button(onClick = start, enabled = !link.busy) {
                    Text(if (link.busy) "Preparando solicitud…" else "Continuar con Google")
                }
            } else Text("Este móvil utiliza un servidor de archivo personalizado.")
            if (link.message.isNotEmpty() && !linked) Text(link.message, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable private fun ArchiveSyncSummary(archive: CloudArchiveState) {
    val progress = archive.knownProgress
    val pending = progress?.let { (it.totalFiles - it.confirmedFiles).coerceAtLeast(0) }
    val summary = when {
        !archive.enabled -> "Envío automático desactivado"
        archive.running -> "Sincronizando archivos…"
        pending == 1 -> "1 archivo pendiente de envío"
        pending != null && pending > 1 -> "$pending archivos pendientes de envío"
        pending == null || !archive.inventoryScanComplete -> "Inventario pendiente de completar"
        else -> "Todos los archivos del inventario están sincronizados"
    }
    Text(summary, style = MaterialTheme.typography.bodyMedium)
    archive.lastSuccessMs?.let {
        val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
        Text("Último envío completado · $date", style = MaterialTheme.typography.bodySmall)
    }
}
