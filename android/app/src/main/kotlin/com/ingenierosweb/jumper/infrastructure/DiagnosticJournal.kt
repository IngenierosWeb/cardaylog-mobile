package com.ingenierosweb.jumper.infrastructure

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset

/** The journal is written before replacing a snapshot so offline changes remain recoverable. */
object DiagnosticJournal {
    @Synchronized fun snapshot(file: File, json: JSONObject) {
        val safe = DiagnosticRedaction.json(json)
        val previous = runCatching { cloudReadCommitted(file) }.getOrNull()
        fun comparable(value: JSONObject): String {
            val copy = JSONObject(value.toString())
            if (file.name == "runtime-context-latest.json") copy.remove("utc")
            return canonical(copy)
        }
        if (previous != null && comparable(previous) == comparable(safe)) return
        val root = generateSequence(file.parentFile) { it.parentFile }.firstOrNull { it.name == "diagnostics" || it.name == "app-diagnostics" }
            ?: error("El diario requiere una raíz de diagnóstico")
        val now = Instant.now()
        val journal = File(root, "journal/${now.atZone(ZoneOffset.UTC).toLocalDate()}.jsonl")
        journal.parentFile!!.mkdirs()
        val row = JSONObject().put("schema_version", 1).put("utc", now.toString())
            .put("path", file.relativeTo(root).invariantSeparatorsPath).put("snapshot", safe)
        FileOutputStream(journal, true).use { output ->
            output.write((row.toString() + "\n").toByteArray(Charsets.UTF_8)); output.fd.sync()
        }
        cloudWrite(file, safe)
        DiagnosticChanges.changed()
    }

    private fun canonical(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(prefix = "{", postfix = "}") {
            JSONObject.quote(it) + ":" + canonical(value.get(it))
        }
        is org.json.JSONArray -> (0 until value.length()).joinToString(prefix = "[", postfix = "]") { canonical(value.get(it)) }
        null, JSONObject.NULL -> "null"
        is String -> JSONObject.quote(value)
        is Boolean, is Number -> value.toString()
        else -> JSONObject.quote(value.toString())
    }
}
