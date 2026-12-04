package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class ProfileDiagnosticsTest {
    private val source = "712"
    private val request = "70A"
    private fun wire(vararg bytes: Int) = bytes.joinToString("") { "%02X".format(it) }
    private val id = wire(34, 160, 177)
    private val stored = wire(24, 0, 170, 85)

    @Test fun physicalRouteRequiresCurrentProtocolAndAPreviouslyObservedSource() {
        val observations = ObservedDiagnosticEcus()
        observations.select(ObdProtocol.CAN11_500)
        val protocol = ObdProtocol.CAN11_500
        val good = "$source 06 41 00 01 00 00 00"
        observations.record("0100", good.replace("41 00", "41 01"))
        observations.record("0100", "7EA 10 0A 41 00 22 33 44 00")
        assertNull(ProfileRoute.forObservedEcu(protocol, source, request, observations.snapshot()))
        observations.record("0100", good)
        val selected = requireNotNull(ProfileRoute.forObservedEcu(protocol, source, request, observations.snapshot()))
        assertEquals("ATCRA$source", selected.receiveFilter()?.command)
        assertEquals("ATCRA", selected.resetFilter()?.command)
        assertNull(ProfileRoute.forObservedEcu(protocol, source, "700", observations.snapshot()))
        assertNull(ProfileRoute.forObservedEcu(ObdProtocol.ISO9141, source, request, observations.snapshot()))
        observations.select(protocol)
        assertTrue(observations.snapshot().isEmpty())
    }

    @Test fun correlatesIdentityCountAndStoredDtcsWithoutInferringStatuses() {
        val field = ProfileDiagnosticRead(id, "Referencia", DiagnosticFormat.ASCII, width = 3)
        val frame = "$source 06 62 A0 B1 41 42 00"
        assertEquals("AB", field.decode(frame, source).identityFields["Referencia"])
        assertFalse(field.matches(frame, "713"))
        assertFalse(field.matches(frame.replace("B1", "B2"), source))
        assertEquals(FaultStatus.ERROR, field.decode(frame.replace("42", "01"), source).status)
        val count = ProfileDiagnosticRead(id, "Cantidad", DiagnosticFormat.COUNT)
        assertEquals(2, count.decode("$source 04 62 A0 B1 02", source).faultCount)
        assertNull(count.decode(frame, source).faultCount)
        val list = ProfileDiagnosticRead(stored, "Almacenados", DiagnosticFormat.DTC)
        val pending = "$source 03 7F 18 78"
        val final = "$source 05 58 01 12 34 A0"
        assertFalse(list.matches(pending, source))
        assertTrue(list.matches("$pending\r$final", source))
        val code = list.decode(final, source).codes.single()
        assertEquals("P1234", code.code)
        assertEquals(160, code.statusByte)
        assertEquals(0, list.decode("$source 02 58 00", source).faultCount)
        assertNull(list.decode(final.replace("58 01", "58 03"), source).faultCount)
        assertEquals(FaultStatus.UNSUPPORTED, list.decode("$source 03 7F 18 31", source).status)
    }

    @Test fun cannotRouteMultiStepExtendedSessionsOrOtherServices() {
        for (command in listOf("ATI", wire(16, 1), wire(39, 1), wire(46, 1, 2), wire(35, 0, 0), "$id\r$id")) {
            for (format in DiagnosticFormat.entries)
                assertThrows(IllegalArgumentException::class.java) { ProfileDiagnosticRead(command, "Test", format) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProfileDiagnosticRead(wire(24, 1, 170, 85), "Disponibles", DiagnosticFormat.DTC)
        }
    }
}
