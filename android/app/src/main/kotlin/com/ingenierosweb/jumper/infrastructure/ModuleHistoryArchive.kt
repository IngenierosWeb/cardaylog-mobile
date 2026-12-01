package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.util.AtomicFile
import com.ingenierosweb.jumper.domain.ModuleHistoryReport
import org.json.JSONObject
import java.io.File

internal class ModuleHistoryArchive(context: Context, private val vin: String) {
    private val directory = File(context.filesDir, "diagnostics")

    /** A stable list allows paging without loading every historical report into memory. */
    fun entries(): List<File> {
        val records = listOf("module-reports", "ford-modules").flatMap { name ->
            File(directory, name).listFiles().orEmpty().filter { it.isFile && it.extension == "json" }
        }.sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })
        if (records.isNotEmpty()) return records
        return listOf("module-report-latest.json", "ford-modules-latest.json").map { File(directory, it) }.filter { it.isFile }
    }

    fun open(file: File): ModuleHistoryReport = AtomicFile(file).openRead().bufferedReader().use {
        ModuleHistoryReportJson.decode(JSONObject(it.readText()), vin)
    }
}
