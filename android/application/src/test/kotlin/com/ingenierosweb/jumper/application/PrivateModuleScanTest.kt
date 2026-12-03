package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PrivateModuleScanTest {
    private val source = "43"
    private val setup = listOf("ATH1", "ATCRA", "ATSP3", "ATIB10", "ATBI", "ATAT1", "ATST32",
        "ATSH" + "44" + source + "F1")
    private val serial = ProfileDiagnosticRead(19.toString(16), "Memoria", DiagnosticFormat.SERIAL_DTC)
    private fun frame(payload: List<Int>, address: Int = source.toInt(16)): String {
        val bytes = listOf(((payload.size + 3) shl 4) + 4, 241, address) + payload
        return (bytes + (bytes.sum() and 255)).joinToString(" ") { "%02X".format(it) }
    }

    @Test fun changesBusOnlyForAssignedModulesAndRejectsBrokenReplies() = runBlocking {
        val route = requireNotNull(ProfileRoute.forSerialFaultMemory(source, source, setup))
        assertNull(ProfileRoute.forSerialFaultMemory(source, source, setup.dropLast(1) + "ATZ"))
        val valid = frame(listOf(83, 18, 52, 0, 0, 0, 0))
        assertTrue(serial.matches(valid, source))
        assertFalse(serial.matches(valid.dropLast(2) + "00", source))
        assertFalse(serial.matches(frame(listOf(83,18,52,0,0,0,0), 62), source))
        assertEquals(FaultStatus.ERROR, serial.decode(frame(listOf(83,0,0,18,52,0,0)), source).status)
        val serialModule = ProfileDiagnosticModule(ModuleHistoryTarget("S", "Serie"), ObdProtocol.ISO9141, source,
            source, listOf(serial), serialRoute = route)
        val read = ProfileDiagnosticRead(listOf(34, 3, 5).joinToString("") { "%02X".format(it) }, "Dato", DiagnosticFormat.COUNT)
        val canModule = ProfileDiagnosticModule(ModuleHistoryTarget("C", "CAN"), ObdProtocol.CAN11_500, "712", "70A",
            listOf(read), directRead = true)
        val sent = mutableListOf<String>()
        val report = ReadProfileDiagnostics().execute(listOf(serialModule, canModule), "test", ObdProtocol.CAN11_500,
            emptySet(), { true }, {}) { _, selected, ecu, _ ->
            sent += ecu
            if (selected.switchesBus) valid else "NO DATA"
        }.report
        assertEquals(listOf("712", source), sent)
        assertFalse(report.modules.first().ecuResponded)
        assertEquals("P1234", report.modules.last().codes.single().code)
        assertEquals(7, route.preparation().size)
    }
}
