package com.ingenierosweb.jumper.presentation.organisms

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ingenierosweb.jumper.application.RoutePoint
import com.ingenierosweb.jumper.presentation.LocalMapTileSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

@SuppressLint("SetJavaScriptEnabled")
@Composable internal fun RecordedRouteMap(segments: List<List<RoutePoint>>, modifier: Modifier = Modifier) {
    if (segments.none { it.isNotEmpty() }) {
        Text("Este viaje no tiene posiciones GPS válidas guardadas.", Modifier.padding(vertical = 16.dp))
        return
    }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val tileSource = LocalMapTileSource.current
    var showSource by remember { mutableStateOf(false) }
    val payload by produceState<String?>(null, segments) {
        value = withContext(Dispatchers.Default) {
            JSONArray(segments.filter { it.isNotEmpty() }.map { segment -> JSONArray(segment.map { point ->
                JSONArray(listOf(point.latitude, point.longitude))
            }) }).toString()
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Recorrido GPS", Modifier.weight(1f).padding(top = 14.dp), style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { webView?.evaluateJavascript("fitRoutes()", null) }, modifier = Modifier.heightIn(min = 48.dp), enabled = webView != null) { Text("Ajustar recorrido") }
    }
    val data = payload
    if (data == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else AndroidView(
        modifier = modifier.fillMaxWidth().height(340.dp),
        factory = { context ->
            WebView(context).apply {
                webView = this
                contentDescription = "Mapa OpenStreetMap del recorrido GPS. Desplaza con el dedo y usa más o menos para ampliar."
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                settings.databaseEnabled = false
                settings.setGeolocationEnabled(false)
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                setDownloadListener { _, _, _, _, _ -> }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                    override fun onPageFinished(view: WebView, url: String) {
                        (view.tag as? String)?.let { view.evaluateJavascript("showRoutes(" + it + ")", null) }
                    }
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val uri = request.url
                        if (uri.scheme == "https" && uri.host == "appassets.androidplatform.net" && uri.port == -1 && uri.query == null && uri.fragment == null) {
                            val asset = uri.path?.removePrefix("/maps/")
                            if (asset in setOf("index.html", "leaflet.js", "leaflet.css", "map.js", "map.css")) {
                                val mime = when { asset!!.endsWith(".js") -> "application/javascript"; asset.endsWith(".css") -> "text/css"; else -> "text/html" }
                                return WebResourceResponse(mime, "UTF-8", 200, "OK", emptyMap(), context.assets.open("maps/" + asset))
                            }
                        }
                        val tile = if (request.method == "GET") runCatching { tileSource.load(uri.toString()) }.getOrNull() else null
                        return tile?.let { WebResourceResponse("image/png", null, 200, "OK", emptyMap(), it.bytes.inputStream()) }
                            ?: WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), byteArrayOf().inputStream())
                    }
                }
                setOnTouchListener { view, event ->
                    view.parent.requestDisallowInterceptTouchEvent(event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL)
                    false
                }
                tag = data
                loadUrl("https://appassets.androidplatform.net/maps/index.html")
            }
        },
        onRelease = { view -> view.stopLoading(); view.destroy() },
        update = { view -> if (view.tag != data) { view.tag = data; view.evaluateJavascript("if(typeof showRoutes==='function')showRoutes(" + data + ")", null) } }
    )
    TextButton(onClick = { showSource = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("© OpenStreetMap contributors · fuente y privacidad") }
    Text("Traza guardada en el móvil. La cartografía usa internet y caché; no incluye descarga de regiones. Los cortes GPS permanecen separados.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (showSource) AlertDialog(onDismissRequest = { showSource = false }, title = { Text("OpenStreetMap") },
        text = { Text("© OpenStreetMap contributors · datos bajo ODbL. https://www.openstreetmap.org/copyright\nCartografía: https://tile.openstreetmap.org\nLeaflet 1.9.4 (BSD-2-Clause). El archivo GPS y sus coordenadas se dibujan localmente. El proveedor recibe las peticiones de las teselas visibles y tu dirección IP; estas peticiones permiten conocer la zona consultada.") },
        confirmButton = { TextButton(onClick = { showSource = false }) { Text("Entendido") } })
}
