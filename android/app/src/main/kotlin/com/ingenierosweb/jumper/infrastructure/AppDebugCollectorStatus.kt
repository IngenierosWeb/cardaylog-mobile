package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.os.Process
import com.ingenierosweb.jumper.BuildConfig
import org.json.JSONObject
import java.io.File
import java.time.Instant

/** Bounded counters only: no log text, exception messages, credentials or transport state. */
internal class AppDebugCollectorStatus(private val context: Context, private val now: () -> Instant = Instant::now) {
    private val created = now().toString()
    private var phase = "starting"
    private var attempts = 0L
    private var lines = 0L
    private var persisted = 0L
    private var writeFailures = 0L
    private var statusWriteFailures = 0L
    private var lastAttempt: String? = null
    private var lastRead: String? = null
    private var lastPersisted: String? = null
    private var lastFailure: String? = null
    private var exitCode: Int? = null

    @Synchronized fun resuming() { phase = "starting" }
    @Synchronized fun resting() { phase = "idle" }
    @Synchronized fun attempting() { phase = "starting"; attempts++; lastAttempt = now().toString() }
    @Synchronized fun reading() { phase = "reading" }
    @Synchronized fun lineRead() { lines++; lastRead = now().toString() }
    @Synchronized fun lineWritten(persistedSuccessfully: Boolean) {
        if (persistedSuccessfully) { persisted++; lastPersisted = now().toString() } else writeFailures++
    }
    @Synchronized fun stopped(code: Int) { phase = "retry_wait"; exitCode = code }
    @Synchronized fun failed(error: Exception) {
        phase = "retry_wait"
        lastFailure = error.javaClass.simpleName.takeIf { it.matches(Regex("[A-Za-z0-9_$]{1,96}")) } ?: "Exception"
    }
    @Synchronized fun interrupted() { phase = "interrupted" }

    @Synchronized fun snapshot(readerAlive: Boolean): JSONObject = JSONObject()
        .put("schema_version", 1).put("utc", now().toString()).put("version", BuildConfig.VERSION_NAME)
        .put("version_code", BuildConfig.VERSION_CODE).put("pid", Process.myPid()).put("started_utc", created)
        .put("scope", "own_process_logcat").put("state", phase).put("reader_thread_alive", readerAlive)
        .put("attempts", attempts).put("last_attempt_utc", lastAttempt ?: JSONObject.NULL)
        .put("lines_read", lines).put("lines_persisted", persisted).put("line_write_failures", writeFailures)
        .put("pending_line_writes", (lines - persisted - writeFailures).coerceAtLeast(0))
        .put("last_line_read_utc", lastRead ?: JSONObject.NULL).put("last_line_persisted_utc", lastPersisted ?: JSONObject.NULL)
        .put("last_exit_code", exitCode ?: JSONObject.NULL).put("last_failure_class", lastFailure ?: JSONObject.NULL)
        .put("status_write_failures", statusWriteFailures)

    @Synchronized fun publish(readerAlive: Boolean): Boolean = try {
        cloudWrite(File(context.filesDir, "app-diagnostics/debug-collector-status-latest.json"), snapshot(readerAlive))
        DiagnosticChanges.changed()
        true
    } catch (_: Exception) {
        synchronized(this) { statusWriteFailures++ }
        false
    }
}
