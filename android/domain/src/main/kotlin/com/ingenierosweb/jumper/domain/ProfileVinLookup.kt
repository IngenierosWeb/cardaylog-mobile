package com.ingenierosweb.jumper.domain

/** A private identity recipe can select local data identifiers and physical endpoints only. */
class ProfileVinLookup(
    private val expectedVin: String, private val engine: String, private val reference: String,
    private val referenceReads: List<String>, private val parameters: String,
    private val requestId: String, private val responseId: String,
    private val txAddress: String, private val rxAddress: String, private val vinRead: String,
) {
    val engineEcu get() = engine
    init {
        require(VinIdentity.normalize(expectedVin) == expectedVin)
        require(engine.matches(byteHex) && engine !in setOf("00", "F1", "FF"))
        require(reference.matches(Regex("[A-Za-z0-9.-]{3,32}")))
        require(referenceReads.size in 1..2 && (referenceReads + vinRead).all { it.matches(Regex("(1A|21)[0-9A-F]{2}")) })
        require(parameters.matches(Regex("[0-9A-F]{4}")) && parameters.takeLast(2) != "00")
        require(listOf(requestId, responseId).all { it.matches(Regex("7[0-9A-F]{2}")) && it.toInt(16) in 0x700..0x7EF && it != "7DF" })
        require(requestId != responseId && listOf(txAddress, rxAddress).all { it.matches(byteHex) && it != "FF" })
    }

    suspend fun identify(observed: Set<String>, current: () -> Boolean,
        exchange: suspend (ProfileReadCommand) -> String): String? {
        if (engine !in observed || !current()) return null
        suspend fun setup(command: String): Boolean {
            if (!current()) return false
            return lines(exchange(Setup(command)), command) == listOf("OK") && current()
        }
        suspend fun read(command: String, extended: Boolean): List<Int>? {
            if (!current()) return null
            val step = Read(command, extended)
            val reply = exchange(step)
            return step.payload(reply)?.takeIf { current() }
        }
        if (!setup("ATSH81${engine}F1")) return null
        val session = read("1081", false) ?: return null
        if (session.take(2) != normalSession && session != listOf(0x7F, 0x10, 0x31)) return null
        var verified = false
        for (command in referenceReads) {
            val result = read(command, false) ?: continue
            if (result.first() == 0x7F) continue
            if (ascii(result.drop(2)).trim() != reference) return null
            verified = true
            break
        }
        if (!verified) return null
        for (command in listOf("ATPC", "ATPB$parameters", "ATSPB", "ATSH$requestId", "ATCEA$txAddress", "ATCRA$responseId")) {
            if (!setup(command)) return null
        }
        if (read("1081", true)?.take(2) != normalSession) return null
        val result = read(vinRead, true) ?: return null
        if (result.size != 19 || result.first() == 0x7F) return null
        return ascii(result.drop(2)).takeIf { current() && it == expectedVin }
    }

    private class Setup(override val command: String) : ProfileReadCommand {
        override fun matches(response: String, ecu: String) = lines(response, command).singleOrNull() in terminal + "OK"
    }

    private inner class Read(override val command: String, private val extended: Boolean) : ProfileReadCommand {
        private val service = command.take(2).toInt(16)
        private val positive = listOf(service + 0x40, command.takeLast(2).toInt(16))
        fun payload(response: String): List<Int>? {
            val raw = lines(response, command).map { it.filterNot(Char::isWhitespace) }
            if (raw.isEmpty() || raw.any { !it.matches(Regex("[0-9A-F]+")) }) return null
            val data = if (extended) extendedPayload(raw) else {
                if (raw.size != 1 || raw[0].length < 10 || raw[0].substring(2, 6) != "F1$engine" ||
                    raw[0].take(2).toInt(16) and 0x80 == 0) return null
                val parsed = StandardObdFrames.parse(raw.single())
                parsed.messages.singleOrNull()?.takeIf { !parsed.incomplete && !it.can && it.ecu == engine }?.bytes
            } ?: return null
            return data.takeIf { it.take(2) == positive || it.size == 3 && it.take(2) == listOf(0x7F, service) && it.last() != 0x78 }
        }
        override fun matches(response: String, ecu: String) = lines(response, command).singleOrNull() in terminal || payload(response) != null
    }

    private fun extendedPayload(raw: List<String>): List<Int>? {
        val frames = raw.map { line ->
            if (!line.startsWith(responseId + rxAddress) || line.length !in 9..19 || line.length % 2 == 0) return null
            line.drop(5).chunked(2).map { it.toInt(16) }
        }
        val first = frames.first()
        if (first[0] shr 4 == 0) {
            val size = first[0]
            return first.drop(1).take(size).takeIf { frames.size == 1 && size in 1 until first.size }
        }
        if (first.size != 7 || first[0] != 0x10 || first[1] != 19) return null
        val payload = first.drop(2).toMutableList()
        var next: Int? = null
        for (frame in frames.drop(1)) {
            val seq = frame[0] and 15
            if (payload.size >= 19 || frame[0] shr 4 != 2 || (next?.let { it != seq } ?: (seq !in 0..1))) return null
            if (frame.size != 7 && frame.size - 1 != 19 - payload.size) return null
            payload += frame.drop(1)
            next = (seq + 1) and 15
        }
        return payload.take(19).takeIf { it.size == 19 }
    }

    private companion object {
        val byteHex = Regex("[0-9A-F]{2}")
        val normalSession = listOf(0x50, 0x81)
        val terminal = setOf("NO DATA", "?", "ERROR", "STOPPED", "CAN ERROR", "UNABLE TO CONNECT", "BUS ERROR")
        fun lines(response: String, command: String) = response.replace('>', '\n').lineSequence()
            .map { it.trim().uppercase(java.util.Locale.ROOT) }.filter { it.isNotEmpty() && it != command }.toList()
        fun ascii(bytes: List<Int>) = bytes.map { it.toChar() }.joinToString("")
    }
}
