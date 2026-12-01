package com.ingenierosweb.jumper.infrastructure

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Collects only this application's process. AppDebugLog redacts before durable daily rotation. */
class AppDebugCollector(context: Context) {
    private val context = context.applicationContext
    private val status = AppDebugCollectorStatus(this.context)
    private val started = AtomicBoolean(false)
    @Volatile private var previousTrace: java.io.InputStream? = null

    private var reader: Thread? = null
    private var heartbeat: Thread? = null
    private var previousExits: Thread? = null
    @Volatile private var process: java.lang.Process? = null
    @Volatile private var generation = 0L

    @Synchronized fun start() {
        if (!started.compareAndSet(false, true)) return
        val current = ++generation
        status.resuming()
        if (previousExits?.isAlive != true) previousExits = Thread({ collectPreviousExits(current) }, "app-previous-exits").apply { isDaemon = true; start() }
        reader = Thread({ collectOwnLogcat(current) }, "app-own-logcat").apply { isDaemon = true; start() }
        heartbeat = Thread({
            while (active(current)) {
                synchronized(this@AppDebugCollector) {
                    if (active(current)) status.publish(reader?.isAlive == true)
                }
                try { Thread.sleep(30_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            }
        }, "app-debug-status").apply { isDaemon = true; start() }
    }

    fun stop() {
        val workers = synchronized(this) {
            if (!started.compareAndSet(true, false)) return
            generation++
            process?.destroy(); process = null
            runCatching { previousTrace?.close() }; previousTrace = null
            listOfNotNull(reader, heartbeat, previousExits).also { threads -> threads.forEach(Thread::interrupt) }
        }
        workers.filter { it !== Thread.currentThread() }.forEach { it.join(1000) }
        status.resting()
        status.publish(false)
    }
    internal fun ownedThreadsAlive(): Boolean = listOfNotNull(reader, heartbeat, previousExits).any { it.isAlive }
    private fun active(current: Long) = started.get() && generation == current && !Thread.currentThread().isInterrupted

    private fun collectOwnLogcat(current: Long) {
        while (active(current)) {
            var owned: java.lang.Process? = null
            try {
                status.attempting()
                // Start at the newest line on resume, never replay the entire logcat buffer.
                val launched = ProcessBuilder("logcat", "-T", "1", "-v", "threadtime", "--pid=${Process.myPid()}", "--uid=${Process.myUid()}")
                    .redirectErrorStream(true).start()
                owned = launched
                synchronized(this) {
                    if (!active(current)) { launched.destroy(); return }
                    process = launched
                }
                status.reading()
                AppDebugLog.record(context, "logcat_started", "Captura del proceso propio iniciada", data = JSONObject().put("pid", Process.myPid()))
                launched.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
                    while (active(current)) {
                        val line = input.readLine() ?: break
                        if (!active(current)) break
                        status.lineRead()
                        status.lineWritten(AppDebugLog.record(context, if (line.startsWith("logcat:")) "logcat_error" else "logcat", line))
                    }
                }
                if (!active(current)) return
                val exitCode = launched.waitFor()
                status.stopped(exitCode)
                AppDebugLog.record(context, "logcat_stopped", "La captura terminó; se reintentará en 30 segundos", data = JSONObject().put("status", exitCode))
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } catch (error: Exception) {
                if (!active(current)) return
                status.failed(error)
                AppDebugLog.record(context, "logcat_failed", "No se pudo capturar el proceso propio; se reintentará en 30 segundos", error)
            } finally {
                owned?.destroy()
                synchronized(this) { if (process === owned) process = null }
            }
            try { Thread.sleep(30_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return }
        }
    }

    private fun collectPreviousExits(current: Long) {
        try {
            val marker = AtomicFile(File(context.filesDir, "app-diagnostics/collected-exits.json"))
            val seen = if (marker.baseFile.exists() || File(marker.baseFile.path + ".bak").exists()) {
                marker.openRead().bufferedReader().use { reader ->
                    val rows = JSONObject(reader.readText()).getJSONArray("ids")
                    (0 until rows.length()).mapTo(linkedSetOf()) { rows.getString(it) }
                }
            } else linkedSetOf()
            val manager = context.getSystemService(ActivityManager::class.java)
            val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, 32)
            for (exit in exits.sortedBy { it.timestamp }) {
                if (!active(current)) return
                if (exit.processName != context.packageName && !exit.processName.startsWith(context.packageName + ":")) continue
                val id = "${exit.timestamp}:${exit.pid}:${exit.reason}:${exit.processName}"
                if (id in seen) continue
                val metadata = JSONObject().put("exit_id", id).put("timestamp_ms", exit.timestamp).put("pid", exit.pid)
                    .put("process_name", exit.processName).put("reason", exit.reason).put("status", exit.status)
                    .put("importance", exit.importance).put("pss_kb", exit.pss).put("rss_kb", exit.rss)
                if (!active(current)) return
                val metadataWritten = AppDebugLog.record(context, "previous_process_exit", exit.description.orEmpty(), data = metadata)
                val traceWritten = try {
                    val stream = exit.traceInputStream
                    if (stream == null) {
                        AppDebugLog.record(context, "previous_process_trace_unavailable", "Android no conserva una traza para esta salida", data = metadata)
                    } else stream.use { input ->
                        synchronized(this) {
                            if (!active(current)) return
                            previousTrace = input
                        }
                        val capture = BoundedExitTrace.read(input, MAX_TRACE_BYTES) { active(current) } ?: return
                        metadata.put("trace_bytes", capture.bytes.size).put("trace_limit_bytes", MAX_TRACE_BYTES).put("trace_truncated", capture.truncated)
                        // Redact as a whole before the common logger splits large messages.
                        val contentWritten = AppDebugLog.record(context, "previous_process_trace", capture.bytes.toString(Charsets.UTF_8), data = metadata)
                        val limitWritten = !capture.truncated || AppDebugLog.record(context, "previous_process_trace_limit", "Traza limitada a 8 MiB; el resto no se ha capturado", data = metadata)
                        contentWritten && limitWritten
                    }
                } catch (error: Exception) {
                    if (!active(current)) return
                    val failureWritten = AppDebugLog.record(context, "previous_process_trace_failed", "Android no permitió leer la traza de esta salida", error, metadata)
                    failureWritten && error !is java.io.IOException
                }
                // An I/O failure must leave this exit eligible on the next start. An explicit,
                // durably recorded missing/denied trace is a completed diagnostic outcome.
                if (!active(current)) return
                if (!metadataWritten || !traceWritten) continue
                seen += id
                marker.baseFile.parentFile?.mkdirs()
                val output = marker.startWrite()
                try {
                    output.write(JSONObject().put("ids", JSONArray(seen.toList().takeLast(256))).toString().toByteArray(Charsets.UTF_8))
                    marker.finishWrite(output)
                } catch (error: Throwable) { marker.failWrite(output); throw error }
            }
        } catch (error: Exception) {
            if (!active(current)) return
            AppDebugLog.record(context, "previous_process_exits_failed", "No se pudo consultar el historial de salidas de esta aplicación", error)
        }
    }

    companion object {
        private const val MAX_TRACE_BYTES = 8 * 1024 * 1024
    }
}
