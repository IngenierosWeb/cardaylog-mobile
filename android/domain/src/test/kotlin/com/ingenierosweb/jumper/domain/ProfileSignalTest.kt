package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class ProfileSignalTest {
    private fun wire(vararg bytes: Int) = bytes.joinToString("") { "%02X".format(it) }
    private val sampleDid = wire(34, 160, 177)
    private fun signal(command: String = sampleDid, signed: Boolean = false, offset: Int = 0, width: Int = 2,
        states: List<ProfileSignal.State> = emptyList()) =
        ProfileSignal("sample", "Muestra", "u", command, offset, width, signed, 0.5, 1.0, states)

    @Test fun oneReadIsCorrelatedToItsResponderAndIdentifier() {
        val signal = signal()
        val response = "7EA 05 62 A0 B1 00 04"
        assertTrue(signal.matches(response, "7EA"))
        assertEquals(3.0, signal.decode(response, "7EA", 10)!!.value, 0.0)
        assertFalse(signal.matches(response, "7E9"))
        assertNull(signal.decode(response.replace("B1", "B2"), "7EA", 10))
        assertNull(signal.decode("$response\r$response", "7EA", 10))
        assertNull(signal.decode("62 A0 B1 00 04", "7EA", 10))
        assertTrue(signal.matches("NO DATA", "7EA"))
        assertNull(signal.decode("NO DATA", "7EA", 10))
        assertTrue(signal.matches("7EA 03 7F 22 31", "7EA"))
        assertNull(signal.decode("7EA 03 7F 22 31", "7EA", 10))
    }

    @Test fun acceptsOnlyOneReadWithBoundedParameters() {
        listOf("", "ATI", "$sampleDid\r", "$sampleDid $sampleDid", "04", wire(33, 0, 0),
            wire(46, 160, 177), wire(16, 1), wire(39, 1), wire(35, 0, 0))
            .forEach { assertThrows(IllegalArgumentException::class.java) { signal(it) } }
        assertThrows(IllegalArgumentException::class.java) { signal(width = 5) }
        assertThrows(IllegalArgumentException::class.java) { signal(offset = -1) }
        assertThrows(IllegalArgumentException::class.java) { signal(width = 1, states = listOf(ProfileSignal.State(256, 1, 0.0))) }
        assertFalse(ReadOnlyCommandPolicy.isAllowed(sampleDid))
    }

    @Test fun signedValuesMasksAndOffsetsFollowTheRemoteDescriptor() {
        assertEquals(0.0, signal(signed = true).decode("7EA 05 62 A0 B1 FF FE", "7EA", 1)!!.value, 0.0)
        val state = signal(command = wire(33, 250), offset = 1, width = 1, states = listOf(ProfileSignal.State(2, 2, 8.0)))
        val reading = state.decode("7EA 04 61 FA 00 06", "7EA", 2)!!
        assertEquals("profile.sample", reading.key)
        assertEquals("Muestra", reading.label)
        assertEquals(8.0, reading.value, 0.0)
        assertNull(state.decode("7EA 03 61 FA 06", "7EA", 2))
    }
}
