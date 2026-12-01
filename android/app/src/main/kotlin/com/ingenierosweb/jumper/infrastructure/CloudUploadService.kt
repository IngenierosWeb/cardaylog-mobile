package com.ingenierosweb.jumper.infrastructure

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ingenierosweb.jumper.application.ArchiveBatchOutcome
import com.ingenierosweb.jumper.application.ArchiveTransferLease
import com.ingenierosweb.jumper.application.ArchiveCompletionGate
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

/** A finite dataSync owner admitted from UI/verified companion, or recreated by Android itself. */
class CloudUploadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runtime get() = CloudArchiveRuntime.get(this)
    private val controls by lazy { getSharedPreferences("cloud-upload-control", MODE_PRIVATE) }
    private var worker: Job? = null
    @Volatile private var ending = false
    private val main = Handler(Looper.getMainLooper())
    private val wake by lazy { getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CarDayLog:ArchiveTransfer").apply { setReferenceCounted(false) } }
    private val lease = object : ArchiveTransferLease {
        override fun acquire() { wake.acquire(90_000) }
        override fun release() { if (wake.isHeld) wake.release() }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Envío de registros", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            runtime.cancel(); end(clearSession = true)
            return START_NOT_STICKY
        }
        if (controls.getBoolean("paused", false) || controls.getBoolean("blocked", false) ||
            intent == null && !controls.getBoolean("session_active", false)) {
            end(clearSession = true)
            return START_NOT_STICKY
        }
        try { startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        catch (error: Exception) {
            runtime.foregroundRejected(error); end(clearSession = true)
            return START_NOT_STICKY
        }
        if (worker?.isActive == true) return START_STICKY
        if (!controls.getBoolean("session_active", false)) controls.edit().putBoolean("session_active", true)
            .putLong("session_started_wall_ms", System.currentTimeMillis()).apply()
        val elapsedBeforeRestart = (System.currentTimeMillis() - controls.getLong("session_started_wall_ms", System.currentTimeMillis())).coerceAtLeast(0)
        val remainingWindow = (MAX_SESSION_MS - elapsedBeforeRestart).coerceAtLeast(0)
        lateinit var owner: Job
        owner = scope.launch(start = CoroutineStart.LAZY) {
            var notifications: Job? = null
            try {
                runtime.foregroundStarted(requireNotNull(coroutineContext[Job]))
                runtime.uploadEventConfirmed("foreground", if (intent == null) "recreated" else "started")
                val deadline = SystemClock.elapsedRealtime() + remainingWindow
                notifications = launch {
                    runtime.state.collect {
                        main.post { if (!ending) runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification()) } }
                        delay(1000)
                    }
                }
                var deferredSince = 0L
                val completion = ArchiveCompletionGate()
                while (isActive && runtime.foregroundAllowed()) {
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) { runtime.foregroundTimedOut(); break }
                    val outcome = if (runtime.hasValidatedNetwork())
                        runtime.syncOnce(minOf(30_000L, remaining), requireNotNull(coroutineContext[Job]), lease)
                    else ArchiveBatchOutcome.DEFERRED
                    when (outcome) {
                        ArchiveBatchOutcome.COMPLETE -> {
                            if (completion.confirmed(outcome) { runtime.uploadEventConfirmed("foreground", "complete") }) break
                            // A terminal marker still needs its own complete ACK pass, even without vehicle bytes.
                            lease.acquire()
                            delay(250)
                        }
                        ArchiveBatchOutcome.PARTIAL -> { deferredSince = 0; delay(250) }
                        ArchiveBatchOutcome.DEFERRED -> {
                            lease.release()
                            runtime.uploadEvent("foreground", "deferred")
                            val now = SystemClock.elapsedRealtime()
                            if (deferredSince == 0L) deferredSince = now
                            val waitLeft = 120_000 - (now - deferredSince)
                            if (waitLeft <= 0) { runtime.ensureDurableRetry(); break }
                            val wait = if (runtime.hasValidatedNetwork()) runtime.retryDelayMs().coerceAtLeast(1000) else waitLeft
                            runtime.awaitForegroundRetry(minOf(wait, waitLeft))
                        }
                    }
                }
                end(clearSession = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                runtime.uploadEvent("foreground", "failed", failureClass = error.javaClass.simpleName)
                runtime.ensureDurableRetry(); end(clearSession = true)
            } finally {
                notifications?.cancel()
                lease.release()
                runtime.foregroundStopped(owner)
            }
        }
        worker = owner; owner.start()
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        runtime.foregroundTimedOut()
        worker?.let(runtime::interruptOwned)
        lease.release()
        end(clearSession = true)
    }

    private fun notification(): Notification {
        val cancel = PendingIntent.getService(this, 0, Intent(this, CloudUploadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val state = runtime.state.value
        val text = state.knownProgress?.let { progress ->
            val pending = android.text.format.Formatter.formatFileSize(this, progress.totalBytes - progress.confirmedBytes)
            val confirmed = android.text.format.Formatter.formatFileSize(this, progress.confirmedBytes)
            "$pending pendientes · $confirmed confirmados"
        } ?: "Preparando archivos pendientes"
        val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Enviando registros al servidor").setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .setSilent(true).setCategory(NotificationCompat.CATEGORY_PROGRESS).addAction(0, "Pausar envío", cancel)
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setContentIntent(PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    private fun end(clearSession: Boolean) {
        ending = true
        if (clearSession) controls.edit().putBoolean("session_active", false).apply()
        lease.release()
        val stop = { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        if (Looper.myLooper() == Looper.getMainLooper()) stop() else main.post(stop)
    }
    override fun onDestroy() {
        worker?.let(runtime::interruptOwned)
        lease.release()
        if (!ending) { runtime.uploadEvent("foreground", "destroyed"); runtime.ensureDurableRetry() }
        runtime.foregroundStopped(worker)
        scope.cancel()
        super.onDestroy()
    }
    companion object {
        const val ACTION_CANCEL = "com.ingenierosweb.jumper.ARCHIVE_PAUSE"
        const val NOTIFICATION_ID = 13004
        const val CHANNEL = "cloud-archive-upload"
        private const val MAX_SESSION_MS = (5 * 60 + 45) * 60_000L
        internal fun startAllowed(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, CloudUploadService::class.java))
        }
    }
}
