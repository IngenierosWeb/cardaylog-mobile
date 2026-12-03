package com.ingenierosweb.jumper.domain

/** One bounded, read-only diagnostic request to an ECU observed on the current bus. */
class ProfileSignal(
    val key: String, val label: String, val unit: String, override val command: String,
    val offset: Int, val width: Int, val signed: Boolean, val scale: Double, val bias: Double,
    val states: List<State> = emptyList(),
) : ProfileReadCommand {
    data class State(val mask: Long, val expected: Long, val value: Double)
    init {
        require(key.matches(Regex("[a-z][a-z0-9_]{0,47}")))
        require(label.length in 1..96 && unit.length <= 24 && (label + unit).none { it.isISOControl() })
        require(command.matches(Regex("21[0-9A-F]{2}|22[0-9A-F]{4}")))
        require(offset in 0..127 && width in 1..4 && scale.isFinite() && bias.isFinite())
        val max = (1L shl (width * 8)) - 1
        require(states.size <= 32 && states.all { it.mask in 1..max && it.expected and it.mask == it.expected && it.value.isFinite() })
    }

    private val request = command.chunked(2).map { it.toInt(16) }
    private val positive = listOf(request.first() + 0x40) + request.drop(1)
    private fun payload(response: String, ecu: String): List<Int>? {
        val lines = response.replace('>', '\n').lineSequence().map(String::trim)
            .filter { it.isNotEmpty() && it != command }.toList()
        if (lines.any { !it.matches(Regex("[0-9A-Fa-f :]+")) }) return null
        val frames = StandardObdFrames.parse(lines.joinToString("\r"))
        if (frames.incomplete) return null
        val frame = frames.messages.singleOrNull() ?: return null
        return frame.bytes.takeIf { frame.ecu == ecu && frame.ecu != "ELM" }
    }
    override fun matches(response: String, ecu: String): Boolean {
        val lines = response.replace('>', '\n').lineSequence().map(String::trim).filter { it.isNotEmpty() && it != command }.toList()
        if (lines.singleOrNull() in setOf("NO DATA", "?", "ERROR", "CAN ERROR", "UNABLE TO CONNECT", "BUS ERROR", "STOPPED")) return true
        val data = payload(response, ecu) ?: return false
        return data.take(positive.size) == positive || (data.size == 3 && data.take(2) == listOf(0x7F, request.first()))
    }
    fun decode(response: String, ecu: String, elapsed: Long): Reading? {
        val data = payload(response, ecu) ?: return null
        if (data.take(positive.size) != positive || data.size < positive.size + offset + width) return null
        val raw = data.drop(positive.size + offset).take(width).fold(0L) { v, byte -> (v shl 8) or byte.toLong() }
        val value = if (states.isNotEmpty()) states.firstOrNull { raw and it.mask == it.expected }?.value ?: return null
        else {
            val number = if (signed && raw and (1L shl (width * 8 - 1)) != 0L) raw - (1L shl (width * 8)) else raw
            number * scale + bias
        }
        return if (value.isFinite()) Reading("profile.$key", value, unit, elapsed, label) else null
    }
}
