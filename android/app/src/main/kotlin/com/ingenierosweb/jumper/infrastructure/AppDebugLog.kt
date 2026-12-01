package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.os.Process
import com.ingenierosweb.jumper.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.UUID

/** One app owner subscribes; writers never wait for network or the cloud mutex. */
object DiagnosticChanges {
    @Volatile var onChanged: (() -> Unit)? = null
    fun changed() { runCatching { onChanged?.invoke() } }
}

object DiagnosticRedaction {
    private val sensitive = Regex("(?i)^(password|passwd|secret|api[_-]?key|access[_-]?token|refresh[_-]?token|authorization|credential|pin|device_key|encryption_key|ble_key|token)$")
    private val assignments = Regex("(?i)(\\b(?:password|passwd|secret|api[_-]?key|access[_-]?token|refresh[_-]?token|token|pin|key)\\s*[\"']?\\s*[:=]\\s*[\"']?)[^\\s,\"';&<>]+")
    private val authorization = Regex("(?i)(\\b(?:bearer|basic)\\s+)[A-Za-z0-9+/=_\\-.]+")
    private val urlUser = Regex("://[^/@\\s]+:[^/@\\s]+@")
    @Volatile private var knownSecrets: Set<String> = emptySet()
    @Synchronized fun registerSecret(value: String) { if (value.length >= 6) knownSecrets = knownSecrets + value }
    fun text(value: String): String {
        var redacted = value
        for (secret in knownSecrets) redacted = redacted.replace(secret, "[REDACTED]")
        return urlUser.replace(authorization.replace(assignments.replace(redacted) { it.groupValues[1] + "[REDACTED]" }) {
            it.groupValues[1] + "[REDACTED]"
        }, "://[REDACTED]@")
    }
    fun json(value: JSONObject): JSONObject {
        val result = JSONObject()
        for (key in value.keys()) {
            val item = value.get(key)
            val privateKey = key.equals("key", ignoreCase = true) && item is String &&
                (item.matches(Regex("[A-Fa-f0-9]{32,}")) || item.length >= 20 && item.matches(Regex("[A-Za-z0-9+/=_-]+")))
            result.put(key, if ((sensitive.matches(key) || privateKey) && item !is Boolean && item != JSONObject.NULL) "[REDACTED]" else redactValue(item))
        }
        return result
    }
    private fun redactValue(value: Any?): Any? = when (value) {
        is JSONObject -> json(value)
        is JSONArray -> JSONArray().also { out -> for (i in 0 until value.length()) out.put(redactValue(value.get(i))) }
        is String -> text(value)
        else -> value
    }
}

/** Independent of vehicle identification and UI; no credentials or network calls in this writer. */
object AppDebugLog {
    @Volatile private var latestContext: JSONObject? = null
    fun setContext(value: JSONObject) { latestContext = DiagnosticRedaction.json(value) }
    @Synchronized fun record(context: Context, kind: String, message: String, error: Throwable? = null, data: JSONObject? = null): Boolean {
        // Reporting a crash or a full disk must never replace the original failure.
        return runCatching {
            val now = Instant.now()
            val owner = if (context is VehicleStorageContext) context.applicationContext else context
            val root = File(owner.filesDir, "app-diagnostics").apply { mkdirs() }
            var file = File(root, "debug-${now.toString().take(10)}.jsonl")
            if (file.length() > 4 * 1024 * 1024) {
                val segment = File(root, "debug-${now.toString().take(10)}-${UUID.randomUUID()}.jsonl")
                check(file.renameTo(segment)) { "No se pudo conservar el segmento de depuración" }
            }
            val row = JSONObject().put("utc", now.toString()).put("version", BuildConfig.VERSION_NAME)
                .put("version_code", BuildConfig.VERSION_CODE).put("pid", Process.myPid()).put("kind", kind)
                .put("message", message).put("stack", error?.stackTraceToString()).put("data", data)
                .put("context", latestContext)
            FileOutputStream(file, true).use { output ->
                output.write((DiagnosticRedaction.json(row).toString() + "\n").toByteArray(Charsets.UTF_8))
                if (error != null || kind.startsWith("previous_process")) output.fd.sync()
            }
            DiagnosticChanges.changed()
            true
        }.getOrDefault(false)
    }
}
