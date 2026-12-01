package com.ingenierosweb.jumper.presentation.organisms

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal data class VehicleDocumentPage(val bitmap: Bitmap, val pages: Int)
internal data class VehicleDocumentViewerUi(val name: String, val load: suspend (Int) -> VehicleDocumentPage)

@Composable internal fun VehicleDocumentViewer(document: VehicleDocumentViewerUi, onDismiss: () -> Unit, onShare: () -> Unit) {
    var page by remember(document) { mutableIntStateOf(0) }
    var zoom by remember(document, page) { mutableFloatStateOf(1f) }
    var offsetX by remember(document, page) { mutableFloatStateOf(0f) }
    var offsetY by remember(document, page) { mutableFloatStateOf(0f) }
    val rendered by produceState<Result<VehicleDocumentPage>?>(null, document, page) {
        value = null
        value = runCatching { document.load(page) }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(document.name, style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss) { Text("Cerrar") }
                    TextButton(onClick = onShare) { Text("Compartir") }
                }
                val result = rendered
                when {
                    result == null -> CircularProgressIndicator()
                    result.isFailure -> Text("No se pudo mostrar este documento. Puedes compartirlo para abrirlo en otra aplicación.")
                    else -> {
                        val content = result.getOrThrow()
                        if (content.pages > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { page-- }, enabled = page > 0) { Text("Anterior") }
                            Text("${page + 1} / ${content.pages}", Modifier.padding(top = 12.dp))
                            TextButton(onClick = { page++ }, enabled = page + 1 < content.pages) { Text("Siguiente") }
                        }
                        Text("Amplía con dos dedos y arrastra para leer.", style = MaterialTheme.typography.bodySmall)
                        Box(Modifier.weight(1f).fillMaxWidth().pointerInput(document, page) {
                            detectTransformGestures { _, pan, scale, _ ->
                                zoom = (zoom * scale).coerceIn(1f, 8f)
                                offsetX = if (zoom == 1f) 0f else offsetX + pan.x
                                offsetY = if (zoom == 1f) 0f else offsetY + pan.y
                            }
                        }) {
                            Image(content.bitmap.asImageBitmap(), document.name, Modifier.fillMaxSize().graphicsLayer {
                                scaleX = zoom; scaleY = zoom; translationX = offsetX; translationY = offsetY
                            })
                        }
                    }
                }
            }
        }
    }
}
