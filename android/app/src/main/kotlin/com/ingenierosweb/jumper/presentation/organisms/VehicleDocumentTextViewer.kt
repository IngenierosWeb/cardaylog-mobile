package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal data class VehicleDocumentTextUi(val text: String, val truncated: Boolean)
internal data class VehicleDocumentTextViewerUi(val name: String, val load: suspend () -> VehicleDocumentTextUi)

@Composable internal fun VehicleDocumentTextViewer(document: VehicleDocumentTextViewerUi, onDismiss: () -> Unit, onShare: () -> Unit) {
    val rendered by produceState<Result<VehicleDocumentTextUi>?>(null, document) { value = runCatching { document.load() } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(document.name, style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss) { Text("Cerrar") }
                    TextButton(onClick = onShare) { Text("Compartir original") }
                }
                val result = rendered
                when {
                    result == null -> CircularProgressIndicator()
                    result.isFailure -> Text("No se pudo mostrar el texto. Puedes compartir el original para abrirlo en otra aplicación.")
                    else -> {
                        val content = result.getOrThrow()
                        if (content.truncated) Text("Vista limitada a los primeros 524.288 caracteres. Comparte el original para consultar el archivo completo.", style = MaterialTheme.typography.bodySmall)
                        SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                            Text(content.text.ifEmpty { "Archivo vacío." }, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
