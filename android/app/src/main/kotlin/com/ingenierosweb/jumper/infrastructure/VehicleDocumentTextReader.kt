package com.ingenierosweb.jumper.infrastructure

import java.io.File

internal data class VehicleDocumentText(val text: String, val truncated: Boolean)
internal const val MAX_DOCUMENT_PREVIEW_CHARACTERS = 512 * 1024

internal fun readVehicleDocumentText(file: File): VehicleDocumentText = file.bufferedReader(Charsets.UTF_8).use { reader ->
    val buffer = CharArray(MAX_DOCUMENT_PREVIEW_CHARACTERS + 1)
    var count = 0
    while (count < buffer.size) {
        val read = reader.read(buffer, count, buffer.size - count)
        if (read < 0) break
        count += read
    }
    VehicleDocumentText(String(buffer, 0, minOf(count, MAX_DOCUMENT_PREVIEW_CHARACTERS)).removePrefix("\uFEFF"), count > MAX_DOCUMENT_PREVIEW_CHARACTERS)
}

internal fun isVehicleTextDocument(name: String, mimeType: String): Boolean = mimeType.startsWith("text/") ||
    mimeType in setOf("application/json", "application/xml", "application/x-ndjson", "application/javascript") ||
    name.substringAfterLast('.', "").lowercase() in setOf("txt", "json", "jsonl", "ndjson", "csv", "tsv", "md", "log", "xml", "yaml", "yml")
