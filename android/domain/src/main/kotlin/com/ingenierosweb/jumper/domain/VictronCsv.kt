package com.ingenierosweb.jumper.domain

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

data class VictronCsvTable(val charset: String, val delimiter: Char, val rows: List<List<String>>)

/** Parses untrusted CSV as text only. Call before archiving any source bytes. */
object VictronCsv {
    const val MAX_BYTES = 16 * 1024 * 1024
    private const val MAX_ROWS = 100_000
    private const val MAX_COLUMNS = 128
    private const val MAX_CELL_CHARACTERS = 4096
    private val delimiters = listOf(',', ';', '\t')
    private val credentialLabels = setOf("pin", "password", "advertisementkey", "encryptionkey", "accesstoken")

    fun parse(bytes: ByteArray): VictronCsvTable {
        require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "Tamaño de CSV no admitido" }
        val (charset, offset) = when {
            bytes.startsWith(0xef, 0xbb, 0xbf) -> Charsets.UTF_8 to 3
            bytes.startsWith(0xff, 0xfe) -> Charsets.UTF_16LE to 2
            bytes.startsWith(0xfe, 0xff) -> Charsets.UTF_16BE to 2
            else -> Charsets.UTF_8 to 0
        }
        val text = decode(bytes, charset, offset)
        require(text.any { !it.isWhitespace() }) { "CSV vacío" }
        require(text.none { it.isISOControl() && it != '\t' && it != '\r' && it != '\n' }) { "El archivo contiene datos binarios" }

        val firstLineEnd = text.indexOfAny(charArrayOf('\r', '\n')).let { if (it < 0) text.length else it }
        val firstLine = text.substring(0, firstLineEnd)
        val directive = firstLine.takeIf { it.startsWith("sep=", ignoreCase = true) }
        val contentOffset = if (directive == null) 0 else {
            require(directive.length == 5 && directive.last() in delimiters) { "Separador CSV no admitido" }
            if (firstLineEnd < text.length && text[firstLineEnd] == '\r') {
                require(firstLineEnd + 1 < text.length && text[firstLineEnd + 1] == '\n') { "Salto de línea CSV no admitido" }
                firstLineEnd + 2
            } else minOf(firstLineEnd + 1, text.length)
        }
        val delimiter = directive?.last() ?: detectDelimiter(text)
        val rows = readRows(text, contentOffset, delimiter, directive)
        require(rows.count { it.size >= 2 } >= 2) { "El CSV debe contener al menos dos filas tabulares" }
        require(rows.none { row -> row.any(::isCredential) }) { "El archivo contiene campos de credenciales" }
        return VictronCsvTable(charset.name(), delimiter, rows)
    }

    private fun ByteArray.startsWith(vararg prefix: Int): Boolean =
        size >= prefix.size && prefix.indices.all { this[it].toInt() and 0xff == prefix[it] }

    private fun decode(bytes: ByteArray, charset: Charset, offset: Int): String = try {
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
    } catch (_: CharacterCodingException) {
        throw IllegalArgumentException("Codificación CSV no válida")
    }

    // Count separators outside quotes before applying limits, so another delimiter cannot hide invalid cells.
    private fun detectDelimiter(text: String): Char {
        val widths = List(delimiters.size) { mutableMapOf<Int, Int>() }
        val counts = IntArray(delimiters.size)
        val previousWidths = IntArray(delimiters.size)
        val consecutiveRows = IntArray(delimiters.size)
        val longestRun = IntArray(delimiters.size)
        var quoted = false
        var rowCount = 0
        fun finishRow() {
            require(++rowCount <= MAX_ROWS) { "Demasiadas filas CSV" }
            counts.indices.forEach { candidate ->
                if (counts[candidate] > 0) {
                    val count = counts[candidate]
                    widths[candidate][count] = (widths[candidate][count] ?: 0) + 1
                    consecutiveRows[candidate] = if (previousWidths[candidate] == count) consecutiveRows[candidate] + 1 else 1
                    longestRun[candidate] = maxOf(longestRun[candidate], consecutiveRows[candidate])
                } else {
                    consecutiveRows[candidate] = 0
                }
                previousWidths[candidate] = counts[candidate]
                counts[candidate] = 0
            }
        }
        var index = 0
        while (index < text.length) {
            val char = text[index]
            when {
                char == '"' -> {
                    if (quoted && index + 1 < text.length && text[index + 1] == '"') index++
                    else quoted = !quoted
                }
                !quoted && (char == '\n' || char == '\r') -> {
                    finishRow()
                    if (char == '\r' && index + 1 < text.length && text[index + 1] == '\n') index++
                }
                !quoted -> delimiters.indexOf(char).takeIf { it >= 0 }?.let { counts[it]++ }
            }
            index++
        }
        if (text.last() != '\n' && text.last() != '\r') finishRow()
        val best = delimiters.indices.maxWithOrNull(compareBy<Int>(
            { widths[it].values.maxOrNull() ?: 0 },
            { longestRun[it] },
            { widths[it].values.sum() }
        ))!!
        require(widths[best].values.sum() >= 2) { "No se reconoce una tabla CSV" }
        return delimiters[best]
    }

    private fun readRows(text: String, offset: Int, delimiter: Char, directive: String?): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        if (directive != null) rows += listOf(directive)
        val row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var closedQuote = false
        fun finishCell() {
            require(row.size < MAX_COLUMNS) { "Demasiadas columnas CSV" }
            row += cell.toString()
            cell.clear()
            closedQuote = false
        }
        fun finishRow() {
            finishCell()
            require(rows.size < MAX_ROWS) { "Demasiadas filas CSV" }
            rows += row.toList()
            row.clear()
        }
        var index = offset
        var rowStarted = false
        while (index < text.length) {
            val char = text[index]
            rowStarted = true
            when {
                quoted && char == '"' -> {
                    if (index + 1 < text.length && text[index + 1] == '"') {
                        cell.append('"')
                        index++
                    } else {
                        quoted = false
                        closedQuote = true
                    }
                }
                quoted -> cell.append(char)
                char == delimiter -> finishCell()
                char == '\r' || char == '\n' -> {
                    if (char == '\r') {
                        require(index + 1 < text.length && text[index + 1] == '\n') { "Salto de línea CSV no admitido" }
                        index++
                    }
                    finishRow()
                    rowStarted = false
                }
                char == '"' -> {
                    require(cell.isEmpty() && !closedQuote) { "Comillas CSV no válidas" }
                    quoted = true
                }
                else -> {
                    require(!closedQuote) { "Contenido después de comillas CSV" }
                    cell.append(char)
                }
            }
            require(cell.length <= MAX_CELL_CHARACTERS) { "Celda CSV demasiado larga" }
            index++
        }
        require(!quoted) { "Comillas CSV sin cerrar" }
        if (rowStarted) finishRow()
        return rows
    }

    private fun isCredential(cell: String): Boolean {
        val labelEnd = cell.indexOfAny(charArrayOf('=', ':', ',', ';', '\t')).let { if (it < 0) cell.length else it }
        val label = cell.substring(0, labelEnd).trim().lowercase(Locale.ROOT)
            .filterNot { it.isWhitespace() || it == '_' || it == '-' }
        return label in credentialLabels
    }
}
