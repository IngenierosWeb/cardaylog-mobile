package com.ingenierosweb.jumper.infrastructure

import java.io.OutputStream

/** Holds metadata snapshots and captured byte limits for append-only files and immutable blocks. */
class DiagnosticExportPlan internal constructor(
    private val sources: List<DiagnosticExportSource>,
    private val deviceJson: String,
    private val tankSettingsJson: String,
) {
    fun writeTo(output: OutputStream) = DiagnosticZipExporter().export(output, sources, deviceJson, tankSettingsJson)
}
