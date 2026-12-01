package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.Reading
import com.ingenierosweb.jumper.domain.StandardObdProtocol
import java.util.Locale

data class LiveEcuInventory(
    val ecu: String,
    val supportedCommands: Set<String> = emptySet(),
    val observedCommands: Set<String> = emptySet(),
    val readings: Map<String, Reading> = emptyMap(),
    val firstSeenElapsedMs: Long,
    val lastSeenElapsedMs: Long
)

data class LiveEcuUpdate(
    val readings: List<Reading>,
    val inventory: List<LiveEcuInventory>,
    val selectedSources: Map<String, String>
)

/** One instance per connection session, consuming normalized Mode 01 responses (also UDS F4xx).
 * Each signal takes the lexicographically first valid responder in its first response and keeps it
 * for the session. A missing/invalid chosen source produces a gap, never an unannounced ECU switch.
 * Inventory retains every responder and each last valid sample independently of shared gauges.
 */
class LiveEcuSession {
    private val inventory = mutableMapOf<String, LiveEcuInventory>()
    private val selectedSources = mutableMapOf<String, String>()

    fun consume(command: String, response: String, elapsedMs: Long): LiveEcuUpdate {
        val normalized = command.uppercase(Locale.ROOT).replace(" ", "")
        val samples = mutableMapOf<String, MutableMap<String, Reading>>()
        for (ecu in StandardObdProtocol.respondingEcus(normalized, response).sorted()) {
            val readings = StandardObdProtocol.decodeAll(normalized, response, elapsedMs, ecu)
            val supported = StandardObdProtocol.supportedPids(normalized, response, ecu)
                .map { "01%02X".format(Locale.ROOT, it) }.toSet()
            val previous = inventory[ecu] ?: LiveEcuInventory(ecu, firstSeenElapsedMs = elapsedMs, lastSeenElapsedMs = elapsedMs)
            inventory[ecu] = previous.copy(
                supportedCommands = previous.supportedCommands + supported,
                observedCommands = previous.observedCommands + normalized,
                readings = previous.readings + readings.associateBy { it.key },
                lastSeenElapsedMs = elapsedMs
            )
            for (reading in readings) samples.getOrPut(reading.key) { mutableMapOf() }[ecu] = reading
        }
        val selected = samples.mapNotNull { (key, byEcu) ->
            val ecu = selectedSources.getOrPut(key) { byEcu.keys.minOrNull()!! }
            byEcu[ecu]
        }
        return snapshot().copy(readings = selected)
    }

    fun snapshot(): LiveEcuUpdate = LiveEcuUpdate(emptyList(), inventory.values.sortedBy { it.ecu }, selectedSources.toMap())
}
