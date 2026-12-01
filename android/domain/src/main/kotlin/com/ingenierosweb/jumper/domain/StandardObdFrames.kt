package com.ingenierosweb.jumper.domain

internal data class ObdMessage(val ecu: String, val bytes: List<Int>, val can: Boolean)
internal data class ObdMessages(val messages: List<ObdMessage>, val incomplete: Boolean)

/** Reassembles transport frames before exposing application bytes. Never consumes partial ISO-TP. */
internal object StandardObdFrames {
    private data class Pending(val size: Int, val bytes: MutableList<Int>, var sequence: Int = 1)
    fun parse(response: String): ObdMessages {
        val messages = mutableListOf<ObdMessage>()
        val pending = mutableMapOf<String, Pending>()
        var incomplete = false
        var numbered: MutableList<Int>? = null
        var numberNext = 0
        var expectedLength: Int? = null
        fun flushNumbered() {
            numbered?.let { bytes ->
                if (expectedLength != null && bytes.size != expectedLength) incomplete = true
                else messages += ObdMessage("ELM", bytes.toList(), false)
            }
            numbered = null
            expectedLength = null
        }
        for (raw in response.uppercase(java.util.Locale.ROOT).replace('>', '\n').split('\r', '\n')) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.matches(Regex("[0-9A-F]{3}")) && line.toInt(16) > 0xF) {
                flushNumbered(); expectedLength = line.toInt(16); continue
            }
            val numberedMatch = Regex("^([0-9A-F]+):\\s*(.*)$").matchEntire(line)
            if (numberedMatch != null) {
                val n = numberedMatch.groupValues[1].toIntOrNull(16) ?: continue
                val data = hex(numberedMatch.groupValues[2])
                if (data == null) { incomplete = true; continue }
                if (n == 0) { val length = expectedLength; flushNumbered(); expectedLength = length; numbered = mutableListOf(); numberNext = 0 }
                if (numbered == null || n != numberNext) { incomplete = true; numbered = null; continue }
                numbered!!.addAll(data); numberNext++; continue
            }
            flushNumbered()
            var ecu = "ELM"
            var can = false
            var body = line
            val tokens = line.split(Regex("\\s+"))
            if (tokens.size > 1 && tokens[0].matches(Regex("[0-9A-F]{3}|[0-9A-F]{8}"))) {
                ecu = tokens[0]; can = true; body = tokens.drop(1).joinToString(" ")
                // Some adapters expose a one-digit DLC between CAN ID and data.
                if (body.isNotEmpty() && body[0] in '0'..'8' && body.getOrNull(1) == ' ') body = body.drop(2)
            } else if (line.matches(Regex("18DA[0-9A-F]{4}(?:[0-9A-F]{2}){2,8}"))) {
                ecu = line.take(8); can = true; body = line.drop(8)
            } else if (line.length % 2 == 1 && line.matches(Regex("[0-9A-F]{3}(?:[0-9A-F]{2}){2,8}"))) {
                ecu = line.take(3); can = true; body = line.drop(3)
            }
            var data = hex(body) ?: continue
            if (data.isEmpty()) continue
            if (!can && data.size == 1 && data[0] in listOf(0x03, 0x07, 0x0A)) continue
            if (!can && data.size >= 5 && data[1] in listOf(0xF1, 0x6B) && (data[0] and 0x80 != 0 || data[0] == 0x48)) {
                ecu = "%02X".format(data[2])
                val length = if (data[0] and 0x80 != 0) data[0] and 0x3F else data.size - 4
                if (length == 0 || data.size != length + 4 || data.dropLast(1).sum() and 255 != data.last()) { incomplete = true; continue }
                messages += ObdMessage(ecu, data.subList(3, data.lastIndex), false); continue
            }
            // Headerless raw PCI frames are also emitted by some ELM clones.
            if (can || data[0] in 0x00..0x2F) {
                when (data[0] shr 4) {
                    0 -> { val size = data[0] and 15; if (size == 0 || size > data.size - 1) incomplete = true else messages += ObdMessage(ecu, data.drop(1).take(size), true) }
                    1 -> {
                        if (data.size < 2) { incomplete = true; continue }
                        if (pending.containsKey(ecu)) incomplete = true
                        pending[ecu] = Pending(((data[0] and 15) shl 8) or data[1], data.drop(2).toMutableList())
                    }
                    2 -> {
                        val p = pending[ecu]
                        if (p == null || data[0] and 15 != p.sequence) { incomplete = true; pending.remove(ecu); continue }
                        p.bytes.addAll(data.drop(1)); p.sequence = (p.sequence + 1) and 15
                        if (p.bytes.size >= p.size) { messages += ObdMessage(ecu, p.bytes.take(p.size), true); pending.remove(ecu) }
                    }
                    else -> incomplete = true
                }
            } else messages += ObdMessage(ecu, data, can)
        }
        flushNumbered()
        return ObdMessages(messages, incomplete || pending.isNotEmpty())
    }
    private fun hex(value: String): List<Int>? {
        val compact = value.replace(Regex("\\s+"), "")
        if (compact.isEmpty() || compact.length % 2 != 0 || !compact.matches(Regex("[0-9A-F]+"))) return null
        return compact.chunked(2).map { it.toInt(16) }
    }
}
