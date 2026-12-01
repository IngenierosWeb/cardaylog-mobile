package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.*
import java.io.File

/** Reads GPS only. Files remain separate so a recovered session never draws an invented connector. */
internal class GpsRouteReader {
    fun read(directory: File, lengths: Map<String, Long>? = null): List<List<RoutePoint>> =
        listOf("gps.csv", "gps-extended.csv").flatMap { name ->
            val file = File(directory, name)
            if (!file.isFile) emptyList() else LimitedInput(file.inputStream(), lengths?.get(name) ?: file.length()).bufferedReader().use { reader ->
                val header = CsvCodec.parse(reader.readLine().orEmpty())
                val rows = reader.lineSequence().map { line ->
                    if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
                    val values = CsvCodec.parse(line)
                    val row = if (values.size == header.size) header.zip(values).toMap() else emptyMap()
                    GpsRouteSample(row["elapsed_ms"]?.toLongOrNull() ?: -1,
                        row.number("latitude") ?: Double.NaN, row.number("longitude") ?: Double.NaN,
                        row.number("accuracy_m"), row["is_mock"]?.equals("true", ignoreCase = true) == true || row["is_mock"] == "1")
                }
                RecordedRoutes.segment(rows)
            }
        }
}
