package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProfileVinLookupTest {
    private val vin = "TEST1234567890123"
    private fun hex(bytes: List<Int>) = bytes.joinToString(" ") { "%02X".format(it) }
    private val primary = hex(listOf(26, 4)).replace(" ", "")
    private val secondary = hex(listOf(33, 5)).replace(" ", "")
    private val vinRead = hex(listOf(33, 6)).replace(" ", "")
    private val plan = ProfileVinLookup(vin, "42", "SAMPLE", listOf(primary, secondary), "820B",
        "710", "718", "02", "F2", vinRead)

    private fun kwp(data: List<Int>): String {
        val frame = listOf(128 + data.size, 241, 66) + data
        return hex(frame + (frame.sum() and 255))
    }
    private fun frames(value: String, sequence: Int = 0): List<String> {
        val data = listOf(97, 6) + value.map(Char::code)
        return listOf("718 F2 " + hex(listOf(16, 19) + data.take(5))) +
            data.drop(5).chunked(6).mapIndexed { i, part -> "718 F2 " + hex(listOf(32 + sequence + i) + part) }
    }
    private fun lookup(reference: String = "SAMPLE ", replies: List<String> = frames(vin), observed: Boolean = true,
        revoke: Boolean = false): Pair<String?, List<String>> = runBlocking {
        val sent = mutableListOf<String>()
        var current = true
        var body = false
        val result = plan.identify(if (observed) setOf("42") else emptySet(), { current }) { step ->
            sent += step.command
            val reply = when (step.command) {
                "ATPC" -> { body = true; "OK" }
                "1081" -> if (body) "718 F2 02 50 81" else kwp(listOf(127, 16, 49))
                primary -> kwp(listOf(127, 26, 17))
                secondary -> kwp(listOf(97, 5) + reference.map(Char::code))
                vinRead -> replies.joinToString("\r").also { if (revoke) current = false }
                else -> "OK"
            }
            if (step.matches(reply, "")) reply else "NO DATA"
        }
        result to sent
    }

    @Test fun requiresLiveReferenceAndCompletePhysicalVin() {
        assertEquals(vin, lookup().first)
        assertEquals(vin, lookup(replies = frames(vin, 1)).first)
        assertNull(lookup(replies = frames(vin.dropLast(1) + "5")).first)
        assertNull(lookup(replies = frames(vin).dropLast(1)).first)
        assertNull(lookup(replies = frames(vin).map { it.replace("718", "719") }).first)
        assertNull(lookup(replies = frames(vin).reversed()).first)
        assertNull(lookup(revoke = true).first)
        val mismatch = lookup(reference = "OTHER")
        assertNull(mismatch.first)
        assertFalse("ATPC" in mismatch.second)
        assertTrue(lookup(observed = false).second.isEmpty())
    }

    @Test fun rejectedStandardVinCanLocateEngineForFingerprintOnly() {
        val ecus = ObservedDiagnosticEcus()
        ecus.select(ObdProtocol.KWP_FAST)
        ecus.record("0902", "BUS INIT: OK\r" + kwp(listOf(127, 9, 18)))
        assertEquals(setOf("42"), ecus.identitySources())
        assertTrue(ecus.snapshot().isEmpty())
        ecus.select(ObdProtocol.KWP_FAST)
        ecus.record("0902", kwp(listOf(127, 26, 18)))
        ecus.record("0902", kwp(listOf(127, 9, 120)))
        assertTrue(ecus.identitySources().isEmpty())
    }
}
