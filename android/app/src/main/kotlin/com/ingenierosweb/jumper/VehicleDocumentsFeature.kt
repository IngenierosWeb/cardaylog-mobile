package com.ingenierosweb.jumper

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ingenierosweb.jumper.application.VehicleHistoryEntry
import com.ingenierosweb.jumper.application.VehicleHistorySection
import com.ingenierosweb.jumper.application.VehicleRefuelHistory
import com.ingenierosweb.jumper.application.VehicleRefuelHistoryEntry
import com.ingenierosweb.jumper.domain.RefuelEntry
import com.ingenierosweb.jumper.infrastructure.VehicleRefuelImportStore
import com.ingenierosweb.jumper.infrastructure.isVehicleRefuelDocument
import com.ingenierosweb.jumper.presentation.organisms.VehicleRefuelHistoryRow
import com.ingenierosweb.jumper.presentation.organisms.VehicleRefuelsPanel
import com.ingenierosweb.jumper.presentation.organisms.VehicleMaintenancePanel
import com.ingenierosweb.jumper.presentation.organisms.VehicleHistoryRequestStatus
import com.ingenierosweb.jumper.infrastructure.VehicleHistoryParser
import com.ingenierosweb.jumper.infrastructure.isVehicleHistoryDocument
import com.ingenierosweb.jumper.infrastructure.historyAttachmentMatches
import com.ingenierosweb.jumper.infrastructure.resolveHistoryAttachment
import com.ingenierosweb.jumper.presentation.organisms.VehicleHistoryRow
import com.ingenierosweb.jumper.infrastructure.isVehicleTextDocument
import com.ingenierosweb.jumper.infrastructure.readVehicleDocumentText
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentTextUi
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentTextViewer
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentTextViewerUi
import com.ingenierosweb.jumper.infrastructure.VehicleDocumentPreview
import com.ingenierosweb.jumper.infrastructure.renderDocumentPreview
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentPage
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentViewerUi
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentViewer
import com.ingenierosweb.jumper.application.VehicleDocumentCategory
import com.ingenierosweb.jumper.domain.Vehicle
import com.ingenierosweb.jumper.infrastructure.CloudArchiveFailure
import com.ingenierosweb.jumper.infrastructure.CloudArchiveRuntime
import com.ingenierosweb.jumper.infrastructure.DownloadedVehicleDocument
import com.ingenierosweb.jumper.infrastructure.LocalVehicleDocument
import com.ingenierosweb.jumper.infrastructure.MAX_VEHICLE_DOCUMENT_BYTES
import com.ingenierosweb.jumper.infrastructure.RemoteVehicleDocument
import com.ingenierosweb.jumper.infrastructure.VehicleArchiveClient
import com.ingenierosweb.jumper.infrastructure.VehicleArchiveIndex
import com.ingenierosweb.jumper.infrastructure.VehicleDocumentSelection
import com.ingenierosweb.jumper.infrastructure.VehicleDocumentStore
import com.ingenierosweb.jumper.infrastructure.downloadVehicleSnapshots
import com.ingenierosweb.jumper.infrastructure.downloadableVehicleSnapshots
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentRow
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentsActions
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentsPanel
import com.ingenierosweb.jumper.presentation.organisms.VehicleDocumentsUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File

@Composable internal fun VehicleDocumentsFeature(vehicle: Vehicle, section: VehicleHistorySection = VehicleHistorySection.DOCUMENTS, nativeRefuels: List<RefuelEntry> = emptyList()) {
    if (section == VehicleHistorySection.MODULES) {
        key(vehicle.id, vehicle.vin) { VehicleModuleHistoryFeature(vehicle) }
        return
    }
    key(vehicle.id, vehicle.vin) { VehicleDocumentsForSelection(vehicle, section, nativeRefuels) }
}

@Composable private fun VehicleDocumentsForSelection(vehicle: Vehicle, section: VehicleHistorySection, nativeRefuels: List<RefuelEntry>) {
    val context = LocalContext.current
    val application = context.applicationContext
    val store = remember(application) { VehicleDocumentStore(application) }
    val refuelStore = remember(application) { VehicleRefuelImportStore(application) }
    val client = remember(application, store) { VehicleArchiveClient(application, store) }
    val runtime = remember(application) { CloudArchiveRuntime.get(application) }
    val archive by runtime.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var operation by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var localError by remember { mutableStateOf<String?>(null) }
    var local by remember { mutableStateOf<List<LocalVehicleDocument>?>(null) }
    var index by remember { mutableStateOf<VehicleArchiveIndex?>(null) }
    var cache by remember { mutableStateOf(CachedVehicleDocuments()) }
    var confirmed by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pending by remember { mutableStateOf<List<VehicleDocumentSelection>>(emptyList()) }
    var pickerVehicle by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var resumeRevision by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) resumeRevision++ }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var history by remember { mutableStateOf<List<VehicleHistoryEntry>>(emptyList()) }
    var historyError by remember { mutableStateOf<String?>(null) }
    var historyScope by remember { mutableStateOf<String?>(null) }
    var refuelCache by remember { mutableStateOf<Pair<String, List<VehicleRefuelHistoryEntry>>?>(null) }
    var refuelError by remember { mutableStateOf<String?>(null) }
    var refuelsLoaded by remember { mutableStateOf(false) }
    var historyLoaded by remember { mutableStateOf(false) }
    var archiveChecked by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<VehicleDocumentPreview?>(null) }

    fun showDocument(file: File, name: String, mimeType: String, share: Boolean) {
        if (!share && (mimeType.startsWith("image/") || mimeType == "application/pdf" || name.endsWith(".pdf", true) || isVehicleTextDocument(name, mimeType))) {
            preview = VehicleDocumentPreview(file, name, mimeType)
        } else openVehicleDocument(context, file, name, mimeType, share)
    }

    DisposableEffect(client) { onDispose { client.cancel() } }

    LaunchedEffect(revision) {
        try {
            local = documentIo { store.localDocuments(vehicle) }
            localError = null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            localError = "No se pudieron leer los documentos guardados en el móvil."
        }
    }

    LaunchedEffect(revision, archive.endpoint, archive.tokenPresent, archive.enabled, archive.detail) {
        try {
            cache = documentIo {
                val current = client.currentScope()
                CachedVehicleDocuments(current, current?.let { store.downloadedDocuments(vehicle, it) }.orEmpty(), client.personalProducer())
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            cache = CachedVehicleDocuments()
        }
    }

    LaunchedEffect(local, archive.filesCompleted, archive.running, archive.endpoint, archive.enabled, archive.detail) {
        confirmed = emptySet()
        try {
            confirmed = documentIo { client.confirmedDocumentIds(vehicle, local.orEmpty()) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Pending stays visible when an ACK cannot be established for the current destination.
        }
    }

    fun work(label: String, fallback: String, action: suspend () -> Unit) {
        if (busy != null) return
        busy = label
        feedback = null
        operation = scope.launch {
            try { action() }
            catch (error: CancellationException) { feedback = "Operación cancelada. Los documentos guardados se conservan."; throw error }
            catch (error: Exception) { feedback = (error as? CloudArchiveFailure)?.safeMessage ?: fallback }
            finally { busy = null; progress = null; revision++ }
        }
    }

    suspend fun refreshArchive() {
        archiveChecked = false
        val received = documentIo { check -> client.list(vehicle, check) }
        index = received
        var documents = documentIo { store.downloadedDocuments(vehicle, received.scope) }
        cache = CachedVehicleDocuments(received.scope, documents, received.personalProducer)
        // Only the small structured history is automatic; originals download when opened.
        received.documents.filter { (isVehicleHistoryDocument(it.originalName) || isVehicleRefuelDocument(it.originalName)) && it.downloadable && it.size <= 4L * 1024 * 1024 }
            .sortedByDescending { it.updatedAt }.distinctBy { it.path }.forEach { document ->
                val downloaded = documentIo { check -> client.download(vehicle, received.scope, document, check) }
                documents = (documents + downloaded).distinctBy { it.document.key }
                cache = cache.copy(documents = documents)
            }
        archiveChecked = true
    }

    LaunchedEffect(archive.endpoint, archive.tokenPresent, archive.enabled, resumeRevision) {
        if (archive.enabled && archive.tokenPresent) {
            work("Actualizando el expediente…", "No se pudo actualizar el expediente. Las copias descargadas siguen disponibles.") {
                refreshArchive()
            }
        }
    }

    LaunchedEffect(cache.documents, local) {
        historyLoaded = false
        val sources = cache.documents.filter { isVehicleHistoryDocument(it.document.originalName) }.sortedByDescending { it.document.updatedAt }.distinctBy { it.document.path }.map { it.document.path to it.file } +
            local.orEmpty().filter { isVehicleHistoryDocument(it.originalName) }.map { it.originalName to it.file }
        val parsed = documentIo { check ->
            sources.map { (path, file) -> runCatching {
                cache.documents.firstOrNull { it.file == file }?.let { store.verifyDownload(it, check) }
                require(file.length() <= 4L * 1024 * 1024)
                VehicleHistoryParser.parse(file.readText(), path, vehicle.vin)
            } }
        }
        val previous = if (historyScope == cache.scope && parsed.any { it.isFailure }) history else emptyList()
        history = (parsed.mapNotNull { it.getOrNull() }.flatten() + previous).distinctBy { it.id }.sortedByDescending { it.date }
        historyScope = cache.scope
        historyError = if (parsed.any { it.isFailure }) "Una transcripción del historial no se pudo leer; los documentos originales siguen disponibles." else null
        historyLoaded = true
    }

    LaunchedEffect(cache.documents, cache.scope) {
        refuelsLoaded = false
        val archiveScope = cache.scope
        if (archiveScope == null || vehicle.vin == null) { refuelCache = null; refuelsLoaded = true; return@LaunchedEffect }
        try {
            val imported = documentIo { check ->
                client.ensureScope(archiveScope)
                val sources = cache.documents.filter { isVehicleRefuelDocument(it.document.originalName) }
                    .sortedByDescending { it.document.updatedAt }.distinctBy { it.document.path }
                sources.forEach { source ->
                    check(); client.ensureScope(archiveScope)
                    store.verifyDownload(source, check)
                    require(source.file.length() <= 1024 * 1024)
                    refuelStore.merge(vehicle, archiveScope, source.file.readText(), source.document.path, source.document.generation)
                }
                client.ensureScope(archiveScope)
                refuelStore.load(vehicle, archiveScope)
            }
            refuelCache = archiveScope to imported
            refuelError = null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { refuelError = "No se pudo incorporar una transcripción. Las copias anteriores y los originales se conservan." }
        finally { refuelsLoaded = true }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = pickerVehicle
        pickerVehicle = null
        if (target != vehicle.id || uris.isEmpty()) return@rememberLauncherForActivityResult
        val selected = uris.distinct()
        if (selected.size > 50) feedback = "Selecciona hasta 50 archivos cada vez."
        else work("Comprobando la selección…", "No se pudieron leer los archivos seleccionados.") {
            pending = documentIo { check -> selected.map { uri -> check(); store.selection(uri) } }
        }
    }

    val visibleIndex = index?.takeIf { it.scope == cache.scope }
    val saved = remember(cache.documents) { cache.documents.associateBy { it.document.key } }
    val downloadable = remember(visibleIndex) { downloadableVehicleSnapshots(visibleIndex?.documents.orEmpty()) }
    val pendingDownloads = downloadable.count { it.key !in saved }
    val serverDocuments = remember(visibleIndex, cache.documents) {
        (cache.documents.map { it.document } + visibleIndex?.documents.orEmpty()).distinctBy { it.key }
    }
    val localRows = local?.map { document ->
        VehicleDocumentRow(document.sha256, document.details.title, document.originalName,
            documentInfo(context, document.details.category, document.details.date, document.size),
            if (document.sha256 in confirmed) "Confirmado en el servidor" else "Pendiente de enviar", canOpen = true)
    }
    val remoteRows = serverDocuments.map { document ->
        val downloaded = document.key in saved
        VehicleDocumentRow(document.key, document.details.title,
            document.originalName,
            documentInfo(context, document.details.category, document.details.date, document.size,
                document.updatedAt.take(10)),
            remoteStatus(document, downloaded, cache.personalProducer),
            canOpen = downloaded, canDownload = document.downloadable && !downloaded && document.size <= MAX_VEHICLE_DOCUMENT_BYTES)
    }

    val historyRows = history.takeIf { historyScope == cache.scope }.orEmpty().map { entry ->
        val attachments = entry.attachments.mapNotNull { path ->
            resolveHistoryAttachment(vehicle, path, null, serverDocuments, local.orEmpty())
        }.distinctBy { it.first }
        VehicleHistoryRow(entry, attachments)
    }

    val documentsUi = VehicleDocumentsUi(localRows, remoteRows, visibleIndex != null, pendingDownloads, pending.map { it.name }, busy, progress, feedback, localError, historyRows, historyError)
    val documentActions = VehicleDocumentsActions(
            pick = {
                pickerVehicle = vehicle.id
                try { picker.launch(DOCUMENT_MIME_TYPES) }
                catch (_: Exception) { pickerVehicle = null; feedback = "Android no pudo abrir el selector de archivos." }
            },
            save = { details ->
                val selected = pending
                pending = emptyList()
                work("Guardando originales…", "No se pudieron guardar los documentos. Revisa el espacio disponible e inténtalo de nuevo.") {
                    val summary = documentIo { check ->
                        var added = 0
                        var duplicates = 0
                        var failed = 0
                        var firstError: String? = null
                        selected.zip(details).forEach { (source, metadata) ->
                            check()
                            try {
                                if (store.importSelection(vehicle, source, metadata, check).duplicate) duplicates++ else added++
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                check()
                                failed++
                                if (firstError == null) firstError = (error as? CloudArchiveFailure)?.safeMessage
                            }
                        }
                        buildList {
                            if (added > 0) add(if (added == 1) "1 documento guardado." else "$added documentos guardados.")
                            if (duplicates > 0) add(if (duplicates == 1) "1 documento ya estaba guardado." else "$duplicates documentos ya estaban guardados.")
                            if (failed > 0) add(if (failed == 1) "1 archivo no se pudo guardar." else "$failed archivos no se pudieron guardar.")
                            firstError?.let(::add)
                        }.joinToString(" ") to added
                    }
                    feedback = summary.first
                    if (summary.second > 0 && archive.enabled) runtime.sendNow()
                }
            },
            dismissPicker = { pending = emptyList() },
            listServer = {
                work("Consultando el archivo privado…", "No se pudo consultar el servidor. Comprueba la conexión e inténtalo de nuevo.") {
                    refreshArchive()
                }
            },
            download = { rowKey ->
                val doc = serverDocuments.firstOrNull { it.key == rowKey }
                val cacheScope = cache.scope
                if (doc != null && cacheScope != null) work("Descargando y verificando el archivo…", "No se pudo descargar el archivo. Comprueba la conexión y el espacio disponible.") {
                    val downloaded = documentIo { check -> client.download(vehicle, cacheScope, doc, check) }
                    if (cache.scope == cacheScope) cache = cache.copy(documents = (cache.documents + downloaded).distinctBy { it.document.key })
                    feedback = "Descarga verificada y guardada para consultar sin conexión."
                }
            },
            downloadAll = {
                val current = visibleIndex
                if (current != null && pendingDownloads > 0) {
                    work("Verificando 0 de ${downloadable.size} archivos…", "No se pudo completar la descarga. Las copias verificadas se conservan.") {
                        progress = 0f
                        var verified = 0
                        try {
                            downloadVehicleSnapshots(downloadable, download = { doc ->
                                documentIo { check -> client.download(vehicle, current.scope, doc, check) }
                            }) { completed, total, downloaded ->
                                verified = completed
                                if (cache.scope == current.scope) cache = cache.copy(documents = (cache.documents + downloaded).distinctBy { it.document.key })
                                progress = completed.toFloat() / total
                                busy = "Verificados $completed de $total archivos…"
                            }
                            feedback = "$verified archivos verificados y disponibles sin conexión."
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            val reason = (error as? CloudArchiveFailure)?.safeMessage ?: "No se pudo completar la descarga."
                            val partial = if (verified > 0) " $verified archivos verificados quedan disponibles." else ""
                            throw CloudArchiveFailure(reason + partial)
                        }
                    }
                }
            },
            open = { rowKey, share ->
                val fallback = if (share) "No se pudo compartir el documento." else "No se pudo abrir el documento. Comprueba que tienes una app compatible."
                val downloaded = saved[rowKey]
                val imported = local?.firstOrNull { it.sha256 == rowKey }
                val cacheScope = cache.scope
                when {
                    downloaded != null && cacheScope != null -> work("Verificando la copia guardada…", fallback) {
                        documentIo { check ->
                            client.ensureScope(cacheScope)
                            store.verifyDownload(downloaded, check)
                            client.ensureScope(cacheScope)
                        }
                        showDocument(downloaded.file, downloaded.document.originalName, downloaded.document.mimeType, share)
                    }
                    downloaded == null && cacheScope != null && serverDocuments.any { it.key == rowKey && it.downloadable } ->
                        work("Descargando el original…", "No se pudo descargar el original. Comprueba tu conexión.") {
                            val document = serverDocuments.first { it.key == rowKey }
                            val received = documentIo { check -> client.download(vehicle, cacheScope, document, check) }
                            cache = cache.copy(documents = (cache.documents + received).distinctBy { it.document.key })
                            showDocument(received.file, document.originalName, document.mimeType, share)
                        }
                    imported != null -> try { showDocument(imported.file, imported.originalName, imported.mimeType, share) }
                        catch (_: Exception) { feedback = fallback }
                }
            },
            cancel = { operation?.cancel(); client.cancel() },
        )
    val imported = refuelCache?.takeIf { it.first == cache.scope }?.second.orEmpty()
    val refuelRows = VehicleRefuelHistory.combine(nativeRefuels, imported, vehicle.vin.orEmpty()).map { entry ->
        val attachments = entry.attachments.mapNotNull { attachment ->
            resolveHistoryAttachment(vehicle, attachment.path, attachment.sha256, serverDocuments, local.orEmpty())
        }.distinctBy { it.first }
        VehicleRefuelHistoryRow(entry, attachments)
    }
    if (vehicle.vin == null && section != VehicleHistorySection.TRIPS) {
        androidx.compose.material3.Text("Esta ficha no tiene VIN guardado. Sus registros locales siguen disponibles; el expediente externo necesita identificar el vehículo.")
    }
    when (section) {
        VehicleHistorySection.TRIPS, VehicleHistorySection.MODULES -> Unit
        VehicleHistorySection.DOCUMENTS -> VehicleDocumentsPanel(documentsUi, documentActions)
        VehicleHistorySection.REFUELS -> {
            VehicleHistoryRequestStatus(busy, feedback, documentActions.cancel)
            VehicleRefuelsPanel(refuelRows, refuelError, busy == null, documentActions.listServer, documentActions.open,
                loading = busy != null || !refuelsLoaded, emptyVerified = archiveChecked)
        }
        VehicleHistorySection.MAINTENANCE -> {
            VehicleHistoryRequestStatus(busy, feedback, documentActions.cancel)
            VehicleMaintenancePanel(historyRows, historyError, busy == null, documentActions.listServer, documentActions.open,
                loading = busy != null || !historyLoaded, emptyVerified = archiveChecked)
        }
    }
    preview?.let { document ->
        val shareOriginal = {
            try { openVehicleDocument(context, document.file, document.name, document.mimeType, true) }
            catch (_: Exception) { feedback = "No se pudo compartir el documento." }
        }
        if (isVehicleTextDocument(document.name, document.mimeType)) {
            val viewer = remember(document) {
                VehicleDocumentTextViewerUi(document.name) {
                    documentIo { readVehicleDocumentText(document.file) }.let { VehicleDocumentTextUi(it.text, it.truncated) }
                }
            }
            VehicleDocumentTextViewer(viewer, onDismiss = { preview = null }, onShare = shareOriginal)
        } else {
            val viewer = remember(document) {
                VehicleDocumentViewerUi(document.name) { page ->
                    documentIo { renderDocumentPreview(document, page) }.let { VehicleDocumentPage(it.bitmap, it.pages) }
                }
            }
            VehicleDocumentViewer(viewer, onDismiss = { preview = null }, onShare = shareOriginal)
        }
    }
}

private data class CachedVehicleDocuments(
    val scope: String? = null,
    val documents: List<DownloadedVehicleDocument> = emptyList(),
    val personalProducer: String? = null,
)

private val DOCUMENT_MIME_TYPES = arrayOf("image/*", "application/pdf", "application/json", "application/zip", "application/x-zip-compressed", "text/*")

private suspend fun <T> documentIo(action: (() -> Unit) -> T): T {
    val caller = currentCoroutineContext()
    return runInterruptible(Dispatchers.IO) { action { caller.ensureActive() } }
}

private fun openVehicleDocument(context: Context, file: File, name: String, mimeType: String, share: Boolean) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file, name)
    val intent = if (share) Intent(Intent.ACTION_SEND).setType(mimeType).putExtra(Intent.EXTRA_STREAM, uri)
    else Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType)
    intent.clipData = ClipData.newRawUri(name, uri)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, null))
}

private fun documentInfo(context: Context, category: VehicleDocumentCategory, date: String, size: Long, updated: String = "", version: String = ""): String =
    listOfNotNull(category.label, date.takeIf(String::isNotBlank), Formatter.formatShortFileSize(context, size),
        updated.takeIf(String::isNotBlank)?.let { "Servidor $it" }, version.takeIf(String::isNotBlank)?.let { "Versión $it" }).joinToString(" · ")

private fun remoteStatus(document: RemoteVehicleDocument, downloaded: Boolean, personalProducer: String?): String {
    val source = when {
        document.importedFromPc -> "Importado desde el ordenador"
        document.producerId == personalProducer -> "Copia de este móvil"
        else -> "Otro origen del archivo"
    }
    val availability = when {
        downloaded -> "Disponible sin conexión"
        document.mode == "append" -> "Registro continuo. Descarga no disponible"
        !document.downloadable -> "Pendiente de verificación en el servidor"
        document.size > MAX_VEHICLE_DOCUMENT_BYTES -> "Supera el límite de descarga de 256 MiB"
        else -> "Disponible para descargar"
    }
    return "$source · $availability"
}
