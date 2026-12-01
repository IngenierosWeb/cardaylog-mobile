package com.ingenierosweb.jumper.domain

/** BLE notification boundaries do not coincide with ELM response boundaries. */
class ElmPromptFramer(private val maxResponseLength: Int = 16_384) {
    private val pending = StringBuilder()

    init { require(maxResponseLength > 0) }

    /** Keeps an unfinished suffix and returns each complete response, including its prompt. */
    fun append(chunk: String): List<String> {
        val completed = mutableListOf<String>()
        for (character in chunk) {
            if (character == '>') {
                pending.append(character)
                completed += pending.toString()
                pending.setLength(0)
            } else {
                check(pending.length < maxResponseLength) { "Respuesta OBD demasiado larga" }
                pending.append(character)
            }
        }
        return completed
    }
}
