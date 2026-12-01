package com.ingenierosweb.jumper.infrastructure

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.companion.CompanionDeviceManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.ingenierosweb.jumper.application.CloudArchivePolicy
import com.ingenierosweb.jumper.application.CloudArchiveState
import com.ingenierosweb.jumper.application.ArchiveDispatchPolicy
import com.ingenierosweb.jumper.application.ArchiveBatchOutcome
import com.ingenierosweb.jumper.application.ArchiveJobRunner
import com.ingenierosweb.jumper.application.ArchiveForegroundPolicy
import com.ingenierosweb.jumper.application.ArchiveTransferLease
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** App-wide owner: one serial queue for foreground, network recovery and scheduled background jobs. */
class CloudArchiveRuntime private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(CloudArchiveState())
    val state: StateFlow<CloudArchiveState> = mutableState.asStateFlow()
    private val mutex = Mutex()
    private val started = AtomicBoolean(false)
    private val workRequested = AtomicBoolean(true)
    private val cancellationGeneration = AtomicLong(0)
    private val http = CloudArchiveHttp()
    private var loop: Job? = null
    private var active: Job? = null
    @Volatile private var syncOwner: Job? = null
    private val ownerMonitor = Any()
    @Volatile private var activeTransferLease: ArchiveTransferLease? = null
    private val controls = context.getSharedPreferences("cloud-upload-control", Context.MODE_PRIVATE)
    private val foregroundPolicy = ArchiveForegroundPolicy(controls.getBoolean("paused", false), controls.getBoolean("blocked", false))
    private val foregroundMutable = MutableStateFlow(false)
    val foregroundDrainActive: StateFlow<Boolean> = foregroundMutable.asStateFlow()
    private val foregroundWakeups = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var foregroundOwner: Job? = null
    @Volatile private var meaningfulPending = false
    @Volatile private var companionOpportunityUntilMs = 0L
    private val lifecycle = UploadLifecycleStatus(File(context.filesDir, "app-diagnostics/upload-lifecycle-latest.json"))
    private val runningJobOwners = java.util.concurrent.ConcurrentHashMap<Int, Job>()
    @Volatile private var settings: CloudArchiveSettings? = null
    internal fun linkedProfileAccount(): CloudArchiveSettings? = settings?.takeIf {
        it.endpoint == CloudArchiveActivation.ENDPOINT && it.accountEmail.isNotBlank() && it.token.isNotBlank()
    }

    private var store: CloudArchiveSettingsStore? = null
    internal val accountLink by lazy {
        ArchiveAccountLink(CloudArchiveSettingsStore(context),
            producer = { mutex.withLock { initialize(); requireNotNull(store).producerId() } },
            install = ::installLinkedAccount)
    }

    private suspend fun installLinkedAccount(attempt: JSONObject, email: String) {
        mutex.withLock {
            initialize()
            val disk = requireNotNull(store)
            val linked = disk.adoptLinkedAccount(attempt, email)
            DiagnosticRedaction.registerSecret(linked.token)
            settings = linked
            mutableState.value = mutableState.value.copy(endpoint = linked.endpoint, enabled = linked.enabled,
                tokenPresent = true, linkedEmail = email)
            if (linked.enabled) {
                workRequested.set(true)
                dispatchPolicy.changed()
                wakeups.trySend(Unit)
            }
            schedule()
        }
    }
    private val dispatchPolicy = ArchiveDispatchPolicy()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val lastImmediateScheduleMs = AtomicLong(0)
    private var callbackRegistered = false
    @Volatile var retryNeeded = false
        private set
    @Volatile private var validatedNetwork: Network? = null
    private val connectivity get() = context.getSystemService(ConnectivityManager::class.java)
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { if (hasNetwork()) recovered(network) }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) recovered(network)
            else {
                if (validatedNetwork == network) validatedNetwork = null
                uploadEvent("network", "unvalidated"); pauseDisconnectedTransfer()
            }
        }
        override fun onLost(network: Network) {
            if (validatedNetwork == network) validatedNetwork = null
            uploadEvent("network", "lost")
            pauseDisconnectedTransfer()
        }
        private fun recovered(network: Network) { if (validatedNetwork != network) { validatedNetwork = network; networkRecovered() } }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        DiagnosticChanges.onChanged = {
            dispatchPolicy.changed()
            workRequested.set(true)
            wakeups.trySend(Unit)
            scheduleImmediate()
        }
        runCatching { connectivity.registerDefaultNetworkCallback(callback); callbackRegistered = true }
        loop = scope.launch {
            mutex.withLock {
                runCatching { initialize(); schedule() }.onFailure {
                    mutableState.value = mutableState.value.copy(detail = "No se pudo abrir la configuración cifrada. Los datos locales se conservan.")
                }
            }
            while (isActive) {
                if (foregroundPolicy.isRunning()) { foregroundDrainActive.first { !it }; continue }
                if (!foregroundPolicy.automaticAllowed() || (!workRequested.get() && !retryNeeded)) {
                    wakeups.receive(); continue
                }
                val wait = dispatchPolicy.delayUntilReady(System.currentTimeMillis())
                if (wait == Long.MAX_VALUE && hasNetwork()) { networkRecovered(); continue }
                if (wait > 0) { withTimeoutOrNull(wait) { wakeups.receive() }; continue }
                tryStartForeground()
                if (!foregroundPolicy.isRunning()) launchAutomaticBatch()?.join()
            }
        }
    }

    fun stop() {
        started.set(false)
        DiagnosticChanges.onChanged = null
        loop?.cancel(); loop = null
        if (callbackRegistered) { runCatching { connectivity.unregisterNetworkCallback(callback) }; callbackRegistered = false }
        cancel()
    }

    /** Empty token retains the credential only for the unchanged destination; UI never receives it. */
    fun configure(endpoint: String, token: String, enabled: Boolean): Job {
        cancel()
        return scope.launch {
            mutex.withLock {
                try {
                    initialize()
                    val normalized = if (endpoint.isBlank() && !enabled) "" else CloudArchivePolicy.endpoint(endpoint)
                    val retainedToken = CloudArchivePolicy.credentialForDestination(settings?.endpoint.orEmpty(), settings?.token.orEmpty(), normalized, token)
                    require(retainedToken.length <= 4096 && retainedToken.none { it.isISOControl() || it.isWhitespace() }) { "Credencial no válida" }
                    require(!enabled || retainedToken.isNotBlank()) { "Introduce la credencial del servidor" }
                    val unchanged = settings?.endpoint == normalized && settings?.token == retainedToken
                    val next = CloudArchiveSettings(normalized, retainedToken, enabled,
                        if (unchanged) settings?.accountEmail.orEmpty() else "",
                        if (unchanged) settings?.previousTokenFingerprint.orEmpty() else "")
                    DiagnosticRedaction.registerSecret(retainedToken)
                    requireNotNull(store).save(next)
                    // Reset immediately on every destination change, even when returning to an earlier URL.
                    requireNotNull(store).queue(normalized, retainedToken)
                    settings = next
                    if (enabled) {
                        foregroundPolicy.resumeExplicitly()
                        controls.edit().putBoolean("paused", false).putBoolean("blocked", false).apply()
                        workRequested.set(true)
                    }
                    dispatchPolicy.networkRecovered()
                    mutableState.value = mutableState.value.copy(endpoint = normalized, enabled = enabled, tokenPresent = retainedToken.isNotBlank(),
                        running = false, linkedEmail = next.accountEmail, victronDevices = emptyList(), knownProgress = null, inventoryCheckedMs = null,
                        inventoryScanComplete = false, detail = if (enabled) "Configurado. Preparando el envío pendiente." else "Archivo privado desactivado")
                    schedule()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    mutableState.value = mutableState.value.copy(running = false, detail = if (error is IllegalArgumentException)
                        "Revisa la URL HTTPS e introduce un token al cambiar de destino. No se ha activado la nueva configuración." else "No se pudo guardar la configuración cifrada. Se conservan los datos locales.")
                }
            }
            if (mutableState.value.enabled) sendNow()
        }
    }

    @Synchronized fun sendNow(): Job {
        workRequested.set(true)
        dispatchPolicy.changed()
        wakeups.trySend(Unit); foregroundWakeups.trySend(Unit)
        tryStartForeground()
        return launchAutomaticBatch() ?: scope.launch { }
    }

    @Synchronized private fun launchAutomaticBatch(): Job? {
        if (!foregroundPolicy.automaticAllowed() || foregroundPolicy.isRunning()) return null
        if (!dispatchPolicy.ready(System.currentTimeMillis())) return null
        active?.takeIf { it.isActive }?.let { return it }
        workRequested.set(false)
        return scope.launch { try { syncOnce(owner = coroutineContext[Job]) } finally { wakeups.trySend(Unit) } }.also { active = it }
    }

    @Synchronized fun cancel() {
        foregroundPolicy.pause()
        controls.edit().putBoolean("paused", true).putBoolean("session_active", false).apply()
        workRequested.set(false)
        cancellationGeneration.incrementAndGet()
        active?.cancel(); active = null
        syncOwner?.let(::interruptOwned)
        foregroundOwner?.let(::interruptOwned)
        context.stopService(android.content.Intent(context, CloudUploadService::class.java))
        schedule()
        uploadEvent("foreground", "cancelled")
        mutableState.value = mutableState.value.copy(running = false, detail = "Envío pausado por ti. Los pendientes se conservan; pulsa Enviar para reanudar.")
        wakeups.trySend(Unit)
    }

    fun interfaceStarted() {
        foregroundPolicy.interfaceStarted()
        workRequested.set(true); wakeups.trySend(Unit)
        tryStartForeground()
    }
    fun interfaceStopped() { foregroundPolicy.interfaceStopped() }
    fun resumeAndSendFromInterface() {
        foregroundPolicy.resumeExplicitly()
        controls.edit().putBoolean("paused", false).putBoolean("blocked", false).apply()
        dispatchPolicy.networkRecovered()
        sendNow()
    }
    fun vehicleSessionEnded() {
        // This opportunity is supplied only by the real vehicle-session handoff, never by boot or a job.
        meaningfulPending = true
        companionOpportunityUntilMs = android.os.SystemClock.elapsedRealtime() + 120_000
        workRequested.set(true)
        tryStartForeground()
        scheduleImmediate(); wakeups.trySend(Unit)
    }

    private fun companionOpportunity(): Boolean = android.os.SystemClock.elapsedRealtime() < companionOpportunityUntilMs &&
        context.checkSelfPermission(Manifest.permission.REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND) == PackageManager.PERMISSION_GRANTED &&
        runCatching { context.getSystemService(CompanionDeviceManager::class.java).associations.isNotEmpty() }.getOrDefault(false)

    private fun tryStartForeground() {
        synchronized(foregroundPolicy) {
            if (!foregroundPolicy.shouldStart(settings?.enabled == true, meaningfulPending, companionOpportunity())) return
            foregroundPolicy.started(); foregroundMutable.value = true
            try { CloudUploadService.startAllowed(context) }
            catch (error: Exception) {
                foregroundPolicy.stopped(); foregroundPolicy.blockForeground(); foregroundMutable.value = false
                uploadEvent("foreground", "start_rejected", failureClass = error.javaClass.simpleName)
                scheduleImmediate()
            }
        }
    }

    internal fun foregroundAllowed(): Boolean = foregroundPolicy.stickyAllowed(settings?.enabled == true ||
        runCatching { CloudArchiveSettingsStore(context).load().enabled }.getOrDefault(false))
    internal fun foregroundStarted(owner: Job) {
        foregroundOwner = owner; foregroundPolicy.started(); foregroundMutable.value = true
        workRequested.set(false)
        active?.takeIf { it !== owner && it.isActive }?.let(::interruptOwned)
    }
    internal fun foregroundStopped(owner: Job?) {
        if (foregroundOwner === owner || foregroundOwner == null) {
            foregroundOwner = null; foregroundPolicy.stopped(); foregroundMutable.value = false; wakeups.trySend(Unit)
        }
    }
    internal fun foregroundTimedOut() {
        foregroundPolicy.blockForeground()
        controls.edit().putBoolean("blocked", true).putBoolean("session_active", false).apply()
        uploadEvent("foreground", "timeout")
        scheduleImmediate()
    }
    internal fun foregroundRejected(error: Exception) {
        foregroundPolicy.blockForeground()
        controls.edit().putBoolean("blocked", true).putBoolean("session_active", false).apply()
        uploadEvent("foreground", "start_rejected", failureClass = error.javaClass.simpleName)
        ensureDurableRetry()
    }
    internal fun interruptOwned(owner: Job) { owner.cancel(); scope.launch { cancelOwned(owner) } }
    internal fun foregroundNeedsRealWork() = meaningfulPending
    internal fun hasValidatedNetwork() = hasNetwork()
    internal fun retryDelayMs() = dispatchPolicy.delayUntilReady(System.currentTimeMillis())
    internal suspend fun awaitForegroundRetry(timeoutMs: Long) { withTimeoutOrNull(timeoutMs) { foregroundWakeups.receive() } }
    internal fun ensureDurableRetry() { retryNeeded = true; schedule(); scheduleImmediate() }
    internal fun uploadEvent(component: String, event: String, reason: Int? = null, failureClass: String? = null, jobId: Int? = null) {
        scope.launch { runCatching { lifecycle.record(component, event, reason, failureClass, jobId) } }
    }
    internal suspend fun uploadEventConfirmed(component: String, event: String, jobId: Int? = null) = withContext(Dispatchers.IO) {
        runCatching { lifecycle.record(component, event, jobId = jobId) }
    }
    internal fun registerJob(jobId: Int, owner: Job) { runningJobOwners[jobId] = owner }
    internal fun unregisterJob(jobId: Int, owner: Job) {
        if (runningJobOwners.remove(jobId, owner)) schedule()
    }
    internal fun jobNetworkChanged(jobId: Int) {
        uploadEvent("job", "network_changed", jobId = jobId)
        if (hasNetwork()) networkRecovered()
    }

    /** Stopping one OS job must not cancel the network request owned by another job or the app. */
    internal fun cancelOwned(owner: Job) {
        owner.cancel()
        synchronized(ownerMonitor) { if (syncOwner === owner) http.cancel() }
    }

    suspend fun syncOnce(maxDurationMs: Long = 60_000, owner: Job? = null, transferLease: ArchiveTransferLease? = null): ArchiveBatchOutcome = withContext(Dispatchers.IO) {
        val generation = cancellationGeneration.get()
        val deadline = android.os.SystemClock.elapsedRealtime() + maxDurationMs.coerceIn(1, 60_000)
        var outcome = ArchiveBatchOutcome.DEFERRED
        mutex.withLock {
            val batchOwner = owner ?: coroutineContext[Job]
            var batchProgress: CloudArchiveInventoryProgress? = null
            var batchEngine: CloudArchiveEngine? = null
            synchronized(ownerMonitor) { syncOwner = batchOwner }
            try {
                if (cancellationGeneration.get() != generation) throw CancellationException("Envío detenido")
                if (android.os.SystemClock.elapsedRealtime() >= deadline) throw ArchiveBatchYield()
                initialize()
                if (!foregroundPolicy.automaticAllowed()) { outcome = ArchiveBatchOutcome.COMPLETE; return@withLock }
                if (foregroundOwner?.isActive == true && foregroundOwner !== owner) {
                    outcome = ArchiveBatchOutcome.COMPLETE; return@withLock
                }
                val privateStore = requireNotNull(store)
                val activation = CloudArchiveActivation(context, privateStore, commit = { configured, check ->
                    // cancel() uses this same monitor: cancelling before the commit cannot enable the archive.
                    synchronized(this@CloudArchiveRuntime) { check(); privateStore.save(configured) }
                }, request = http::activate)
                if (activation.available()) {
                    if (!hasNetwork()) {
                        uploadEvent("runtime", "offline")
                        dispatchPolicy.deferredForNetwork()
                        retryNeeded = true
                        mutableState.value = mutableState.value.copy(detail = "Alta privada preparada. Se activará cuando vuelva internet.")
                        return@withLock
                    }
                    mutableState.value = mutableState.value.copy(running = true, detail = "Activando el archivo privado de este móvil…")
                    val activationJob = coroutineContext[Job]
                    activation.activate {
                        activationJob?.ensureActive()
                        if (cancellationGeneration.get() != generation) throw CancellationException("Envío detenido")
                    }?.let { configured ->
                        DiagnosticRedaction.registerSecret(configured.token)
                        settings = configured
                        mutableState.value = mutableState.value.copy(endpoint = configured.endpoint, enabled = true, tokenPresent = true)
                        schedule()
                    }
                }
                val current = requireNotNull(settings)
                if (!current.enabled) { retryNeeded = false; outcome = ArchiveBatchOutcome.COMPLETE; return@withLock }
                if (!hasNetwork()) {
                    uploadEvent("runtime", "offline")
                    dispatchPolicy.deferredForNetwork()
                    retryNeeded = true
                    mutableState.value = mutableState.value.copy(running = false, detail = "Sin conexión a internet. Los datos quedan pendientes en el móvil.")
                    return@withLock
                }
                activeTransferLease = transferLease
                transferLease?.acquire()
                if (!hasNetwork()) {
                    transferLease?.release(); dispatchPolicy.deferredForNetwork(); retryNeeded = true
                    return@withLock
                }
                val status = File(privateStore.directory, "status.json")
                val job = coroutineContext[Job]
                val checkActive = {
                    job?.ensureActive()
                    if (cancellationGeneration.get() != generation) throw CancellationException("Envío detenido")
                    if (android.os.SystemClock.elapsedRealtime() > deadline) throw ArchiveBatchYield()
                    Unit
                }
                val queueDirectory = privateStore.queue(current.endpoint, current.token)
                val engine = CloudArchiveEngine(queueDirectory, privateStore.producerId(),
                    checkActive = checkActive, onProgress = { bytes ->
                        mutableState.value = mutableState.value.copy(bytesSent = mutableState.value.bytesSent + bytes)
                    }, upload = { request -> http.upload(current, request) })
                batchEngine = engine
                var lastVictronReviewMs = 0L
                var inventory: List<CloudArchiveSource> = emptyList()
                fun reviewVictron(force: Boolean = false) {
                    val now = System.currentTimeMillis()
                    if (!force && now - lastVictronReviewMs < 5_000) return
                    val summary = VictronArchiveProgress.summarize(inventory, engine, now)
                    mutableState.value = mutableState.value.copy(victronDevices = summary)
                    lastVictronReviewMs = now
                }
                if (!hasNetwork()) {
                    mutableState.value = mutableState.value.copy(running = false, detail = "Sin conexión a internet. Los datos quedan pendientes en el móvil.")
                    return@withLock
                }
                mutableState.value = mutableState.value.copy(running = true, filesCompleted = 0, bytesSent = 0, detail = "Preparando archivos actuales e históricos…")
                engine.flushPending()
                val scanner = CloudArchiveScanner(context, checkActive)
                val files = scanner.scanCurrent()
                val progress = CloudArchiveInventoryProgress()
                batchProgress = progress
                fun inventoryProgress(sources: List<CloudArchiveSource>, completeInventory: Boolean = false) {
                    progress.replace(sources, completeInventory) { source -> checkActive(); engine.confirmedBytes(source) }
                    val checkedMs = System.currentTimeMillis()
                    val counts = progress.snapshot()
                    meaningfulPending = progress.meaningfulPendingBytes() > 0
                    tryStartForeground()
                    mutableState.value = mutableState.value.copy(knownProgress = counts, inventoryCheckedMs = checkedMs,
                        inventoryScanComplete = progress.completeInventory,
                        filesCompleted = counts.confirmedFiles, filesPending = counts.totalFiles - counts.confirmedFiles)
                }
                inventoryProgress(files)
                val complete = CloudArchiveBatch(queueDirectory, engine, checkActive = checkActive).run(files,
                    refreshCurrent = { scanner.scanCurrent() },
                    discoverHistory = { scanner.scan().also { inventory = it; inventoryProgress(it, completeInventory = true) } }) { source, _ ->
                    reviewVictron()
                    progress.review(source, engine.confirmedBytes(source))
                    val counts = progress.snapshot()
                    mutableState.value = mutableState.value.copy(detail = "Enviando archivos actuales e históricos…",
                        knownProgress = counts, filesCompleted = counts.confirmedFiles,
                        filesPending = counts.totalFiles - counts.confirmedFiles)
                }
                reviewVictron(force = true)
                val now = System.currentTimeMillis()
                if (complete) cloudWrite(status, JSONObject().put("last_success_ms", now))
                dispatchPolicy.succeeded(now, complete)
                retryNeeded = !complete
                meaningfulPending = progress.meaningfulPendingBytes() > 0
                outcome = if (complete) ArchiveBatchOutcome.COMPLETE else ArchiveBatchOutcome.PARTIAL
                mutableState.value = mutableState.value.copy(running = false, lastSuccessMs = if (complete) now else mutableState.value.lastSuccessMs,
                    detail = when {
                        files.isEmpty() -> "Todavía no hay archivos reales que enviar."
                        !complete -> "Lote confirmado. Quedan archivos pendientes; el envío continuará automáticamente."
                        else -> "Archivo actualizado. Los originales siguen en el móvil."
                    })
            } catch (_: ArchiveBatchYield) {
                retryNeeded = true
                outcome = ArchiveBatchOutcome.PARTIAL
                dispatchPolicy.succeeded(System.currentTimeMillis(), complete = false)
                mutableState.value = mutableState.value.copy(running = false,
                    detail = "Lote confirmado hasta el último bloque; continuando con los datos pendientes.")
            } catch (error: CancellationException) {
                mutableState.value = mutableState.value.copy(running = false, detail = "Envío detenido. Los datos pendientes se conservan.")
                throw error
            } catch (error: Exception) {
                if (!coroutineContext.isActive || cancellationGeneration.get() != generation) {
                    mutableState.value = mutableState.value.copy(running = false, detail = "Envío detenido. Los datos pendientes se conservan.")
                    throw CancellationException("Envío detenido")
                }
                if (hasNetwork()) dispatchPolicy.failed(System.currentTimeMillis()) else dispatchPolicy.deferredForNetwork()
                uploadEvent("runtime", "failed", failureClass = error.javaClass.simpleName)
                retryNeeded = true
                AppDebugLog.record(context, "archive_failure", "No se pudo confirmar el envío; originales y bloque pendiente conservados", error,
                    JSONObject().put("endpoint_host", runCatching { java.net.URI(settings?.endpoint).host }.getOrNull()))
                mutableState.value = mutableState.value.copy(running = false, detail = when (error) {
                    is CloudArchiveFailure -> error.safeMessage
                    is IOException -> "No se pudo completar el envío. Se conserva el pendiente y se reintentará."
                    else -> "No se pudo preparar el archivo. Los datos locales se conservan. Revisa la configuración y el espacio disponible."
                })
            } finally {
                // Renew the finite lease on the next real partial step, without a sleep gap between chunks.
                if (outcome != ArchiveBatchOutcome.PARTIAL) transferLease?.release()
                if (activeTransferLease === transferLease) activeTransferLease = null
                batchProgress?.let { progress ->
                    if (coroutineContext.isActive) batchEngine?.let { engine -> progress.recheck(engine::confirmedBytes) }
                    else progress.markPartial()
                    val now = System.currentTimeMillis()
                    val current = progress.snapshot()
                    meaningfulPending = progress.meaningfulPendingBytes() > 0
                    if (outcome == ArchiveBatchOutcome.COMPLETE && current.confirmedFiles != current.totalFiles) {
                        outcome = ArchiveBatchOutcome.PARTIAL; retryNeeded = true
                        dispatchPolicy.succeeded(now, complete = false)
                    }
                    mutableState.value = mutableState.value.copy(knownProgress = current, inventoryCheckedMs = now,
                        inventoryScanComplete = progress.completeInventory, filesCompleted = current.confirmedFiles,
                        filesPending = current.totalFiles - current.confirmedFiles)
                    runCatching { progress.publish(File(context.filesDir, "app-diagnostics"), now) }.onSuccess { changed ->
                        if (changed && outcome == ArchiveBatchOutcome.COMPLETE) {
                            outcome = ArchiveBatchOutcome.PARTIAL
                            retryNeeded = true
                            dispatchPolicy.succeeded(now, complete = false)
                            mutableState.value = mutableState.value.copy(detail = "Contenido confirmado; finalizando el resumen del archivo.")
                        }
                    }.onFailure {
                        AppDebugLog.record(context, "archive_progress_failed", "No se pudo guardar el resumen del archivo", it)
                    }
                }
                synchronized(ownerMonitor) { if (syncOwner === batchOwner) syncOwner = null }
                schedule()
                wakeups.trySend(Unit)
            }
        }
        outcome
    }

    private fun initialize() {
        if (settings != null) return
        val disk = store ?: CloudArchiveSettingsStore(context).also { store = it }
        val loaded = disk.load()
        DiagnosticRedaction.registerSecret(loaded.token)
        val status = File(disk.directory, "status.json")
        val lastSuccess = if (status.exists()) cloudRead(status).optLong("last_success_ms").takeIf { it > 0 } else null
        settings = loaded
        scheduleImmediate()
        val awaitingActivation = CloudArchiveActivation(context, disk, request = http::activate).available()
        mutableState.value = mutableState.value.copy(endpoint = loaded.endpoint, enabled = loaded.enabled, tokenPresent = loaded.token.isNotBlank(),
            linkedEmail = loaded.accountEmail, lastSuccessMs = lastSuccess, detail = when {
                !foregroundPolicy.automaticAllowed() -> "Envío pausado por ti. Pulsa Enviar para reanudar."
                loaded.enabled -> "Pendiente de comprobar el archivo"
                awaitingActivation -> "Alta privada preparada. Activación automática pendiente."
                else -> "Archivo privado desactivado"
            })
    }

    private fun hasNetwork(): Boolean {
        val network = connectivity.activeNetwork ?: return false
        return connectivity.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun networkRecovered() {
        dispatchPolicy.networkRecovered()
        uploadEvent("network", "validated")
        foregroundWakeups.trySend(Unit)
        if (workRequested.get() || retryNeeded || meaningfulPending) wakeups.trySend(Unit)
    }

    private fun pauseDisconnectedTransfer() {
        if (hasNetwork()) return
        activeTransferLease?.release()
        val owner = syncOwner ?: return
        scope.launch { synchronized(ownerMonitor) {
            if (syncOwner === owner && !hasNetwork()) http.cancel()
        } }
    }

    private fun scheduleImmediate() {
        if (settings?.enabled != true || !foregroundPolicy.automaticAllowed()) return
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = lastImmediateScheduleMs.get()
        if (now - previous < 5000 || !lastImmediateScheduleMs.compareAndSet(previous, now)) return
        runCatching {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(IMMEDIATE_JOB_ID) == null)
                scheduler.schedule(JobInfo.Builder(IMMEDIATE_JOB_ID, ComponentName(context, CloudSyncJobService::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(1000).setPersisted(true)
                    .setBackoffCriteria(10_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
        }
    }

    private fun schedule() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val needsActivation = store?.let { CloudArchiveActivation(context, it, request = http::activate).available() } == true
        if (!foregroundPolicy.automaticAllowed() || settings?.enabled != true && !needsActivation) { scheduler.cancel(JOB_ID); scheduler.cancel(IMMEDIATE_JOB_ID); return }
        val pending = needsActivation || retryNeeded || meaningfulPending || mutableState.value.knownProgress?.let { it.confirmedBytes < it.totalBytes } == true
        if (!pending) { if (!runningJobOwners.containsKey(JOB_ID)) scheduler.cancel(JOB_ID); return }
        if (scheduler.getPendingJob(JOB_ID) != null) return
        scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, CloudSyncJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15 * 60 * 1000L).setPersisted(true)
            .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
    }

    companion object {
        private const val JOB_ID = 13002
        private const val IMMEDIATE_JOB_ID = 13003
        @Volatile private var instance: CloudArchiveRuntime? = null
        fun get(context: Context): CloudArchiveRuntime = instance ?: synchronized(this) {
            instance ?: CloudArchiveRuntime(context.applicationContext).also { instance = it }
        }
    }
}

private class ArchiveBatchYield : Exception()

class CloudSyncJobService : JobService() {
    private class Running(val task: Job, var stopped: Boolean = false)
    private val jobs = mutableMapOf<Int, Running>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onStartJob(params: JobParameters): Boolean {
        if (CloudArchiveRuntime.get(this).foregroundDrainActive.value) return false
        lateinit var running: Running
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val runtime = CloudArchiveRuntime.get(this@CloudSyncJobService)
            var retry = true
            try {
                runtime.uploadEventConfirmed("job", "started", jobId = params.jobId)
                val owner = requireNotNull(coroutineContext[Job])
                retry = ArchiveJobRunner().run(beforeFinish = { runtime.uploadEventConfirmed("job", "complete", jobId = params.jobId) }) { remaining ->
                    if (runtime.foregroundDrainActive.value) ArchiveBatchOutcome.COMPLETE else runtime.syncOnce(remaining, owner)
                }
            } finally {
                synchronized(jobs) {
                    if (jobs[params.jobId] === running) {
                        jobs.remove(params.jobId)
                        if (!running.stopped && isActive) {
                            if (retry) runtime.uploadEvent("job", "deferred", jobId = params.jobId)
                            jobFinished(params, retry)
                            mainExecutor.execute { runtime.unregisterJob(params.jobId, running.task) }
                        }
                    }
                }
            }
        }
        running = Running(task)
        CloudArchiveRuntime.get(this).registerJob(params.jobId, task)
        synchronized(jobs) { jobs.put(params.jobId, running)?.let { previous ->
            previous.stopped = true; CloudArchiveRuntime.get(this).interruptOwned(previous.task)
        } }
        task.start()
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        synchronized(jobs) { jobs.remove(params.jobId)?.let { running ->
            running.stopped = true; CloudArchiveRuntime.get(this).interruptOwned(running.task)
            CloudArchiveRuntime.get(this).unregisterJob(params.jobId, running.task)
            CloudArchiveRuntime.get(this).uploadEvent("job", "stopped", reason = params.stopReason, jobId = params.jobId)
        } }
        return true
    }
    override fun onNetworkChanged(params: JobParameters) {
        CloudArchiveRuntime.get(this).jobNetworkChanged(params.jobId)
    }
    override fun onDestroy() {
        synchronized(jobs) {
            jobs.forEach { (id, running) ->
                running.stopped = true
                CloudArchiveRuntime.get(this).interruptOwned(running.task)
                CloudArchiveRuntime.get(this).unregisterJob(id, running.task)
            }
            jobs.clear()
        }
        scope.cancel()
        super.onDestroy()
    }
}
