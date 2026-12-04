package com.ingenierosweb.jumper.infrastructure

import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ingenierosweb.jumper.MainActivity
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.domain.ObdProtocol
import com.ingenierosweb.jumper.presentation.organisms.LiveDiagnostics
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VehicleSignalProfileUiTest {
    private val testDid = listOf(160, 177)
    private val readCommand = (listOf(34) + testDid).joinToString("") { "%02X".format(it) }
    private val vin = "TESTVEH1C00000001"
    private val descriptor = """{
        "schema_version":1,"vin":"$vin","revision":"synthetic",
        "operations":{"signal.sample":["$readCommand"]},
        "values":{"signal.protocol":"CAN11_500","signal.ecu":"7EA","signal.sample.label":"Muestra del perfil",
        "signal.sample.unit":"uds","signal.sample.offset":"0","signal.sample.width":"1",
        "signal.sample.bias":"1","signal.sample.scale":"2"}}"""

    @Test fun rejectsWrongIdentityProtocolAndMultiStepOperation() {
        assertNull(VehicleSignalProfile.parse(JSONObject(descriptor), vin.dropLast(1) + "2", ObdProtocol.CAN11_500))
        assertNull(VehicleSignalProfile.parse(JSONObject(descriptor), vin, ObdProtocol.CAN29_500))
        assertNull(VehicleSignalProfile.parse(JSONObject(descriptor.replace(readCommand, "ATI")), vin, ObdProtocol.CAN11_500))
        val multi = JSONObject(descriptor)
        multi.getJSONObject("operations").getJSONArray("signal.sample").put(readCommand)
        assertNull(VehicleSignalProfile.parse(multi, vin, ObdProtocol.CAN11_500))
    }

    @Test fun explicitModuleScanPersistsOnlyObservedReadsAndExplainsOtherTransports() = kotlinx.coroutines.runBlocking {
        val ecu = "712"
        val storedRead = listOf(24, 0, 170, 85).joinToString("") { "%02X".format(it) }
        val descriptor = JSONObject().put("schema_version", 1).put("vin", vin).put("revision", "test")
        val operations = JSONObject()
        val values = JSONObject()
        fun module(id: String, protocol: String, address: String, destination: String) {
            values.put("module.$id.label", "Unidad $id").put("module.$id.protocol", protocol)
                .put("module.$id.ecu", address).put("module.$id.request_ecu", destination)
            for ((key, format, command) in listOf(Triple("field", "ascii", readCommand), Triple("stored", "dtc_counted_status", storedRead))) {
                val keyName = "diagnostic.$id.$key"
                values.put("$keyName.label", "Dato $key").put("$keyName.format", format)
                operations.put(keyName, org.json.JSONArray().put(command))
            }
        }
        module("A", "CAN11_500", ecu, "70A")
        module("B", "CAN11_500", "713", "70B")
        module("C", "ISO9141", "55", "55")
        descriptor.put("values", values).put("operations", operations)
        val modules = VehicleDiagnosticProfile.parse(descriptor, vin)
        assertTrue(VehicleDiagnosticProfile.parse(descriptor, vin.dropLast(1) + "3").isEmpty())
        val sent = mutableListOf<String>()
        val report = com.ingenierosweb.jumper.application.ReadProfileDiagnostics().execute(
            modules, "2026-01-03T01:02:00Z", ObdProtocol.CAN11_500, setOf(ecu), { true }, {}) { operation, _, target, _ ->
            assertEquals(ecu, target)
            sent += operation.command
            if (operation.command == storedRead) "$ecu 05 58 01 12 34 20" else "$ecu 05 62 A0 B1 41 42"
        }.report
        assertEquals(listOf(readCommand, storedRead), sent)
        assertEquals(1, report.modules[0].faultCount)
        assertEquals("AB", report.modules[0].identityFields["Dato field"])
        assertTrue(report.modules[1].reads.single().message.contains("observada"))
        assertTrue(report.modules[2].reads.single().message.contains("transporte"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "module-history-").toFile()
        val local = object : android.content.ContextWrapper(context) { override fun getFilesDir() = directory }
        try {
            val store = DiagnosticStore(local)
            store.setVehicleDescriptor(com.ingenierosweb.jumper.domain.Vehicle("sample", "Vehículo", vin))
            store.saveModuleHistoryReport(report)
            assertEquals(report, store.loadModuleHistoryReport())
            val archive = ModuleHistoryArchive(local, vin)
            assertEquals(report, archive.open(archive.entries().single()))
            val older = report.copy(utc = "2026-01-02T01:02:00Z")
            val oldDir = java.io.File(directory, "diagnostics/ford-modules").apply { mkdirs() }
            java.io.File(oldDir, "previous.json").writeText(ModuleHistoryReportJson.encode(older, vin).toString())
            assertEquals(setOf(report, older), archive.entries().map(archive::open).toSet())
        } finally { directory.deleteRecursively() }
        val roundtrip = ModuleHistoryReportJson.decode(ModuleHistoryReportJson.encode(report, vin), vin)
        assertEquals(report, roundtrip)
        assertPresented("Unidad A", "AB") {
            androidx.compose.foundation.layout.Column {
                com.ingenierosweb.jumper.presentation.organisms.ModuleReportDetails(roundtrip)
            }
        }
        val legacy = ModuleHistoryReportJson.encode(report, vin)
        legacy.getJSONArray("modules").getJSONObject(0).remove("target_label")
        assertEquals("A", ModuleHistoryReportJson.decode(legacy, vin).modules.first().target.label)
        var allowed = true
        var exchanges = 0
        val interrupted = runCatching {
            com.ingenierosweb.jumper.application.ReadProfileDiagnostics().execute(modules, report.utc, ObdProtocol.CAN11_500,
                setOf(ecu), { allowed }, {}) { _, _, _, _ ->
                exchanges++
                allowed = false
                "$ecu 05 62 A0 B1 41 42"
            }
        }.getOrNull()
        assertEquals(1, exchanges)
        assertTrue(interrupted?.report?.modules?.none { it.ecuResponded } != false)
    }

    @Test fun rendersProfileLabelAndDecodedSampleInLiveDiagnostics() {
        val profile = requireNotNull(VehicleSignalProfile.parse(JSONObject(descriptor), vin, ObdProtocol.CAN11_500))
        val reading = requireNotNull(profile.signals.single().decode("7EA 04 62 A0 B1 03", profile.ecu, SystemClock.elapsedRealtime()))
        val state = AppState(identityConfirmed = true, vehicleSessionActive = true, readings = mapOf(reading.key to reading),
            readingSources = mapOf(reading.key to profile.ecu))
        assertPresented("Muestra del perfil", "uds") { Column { LiveDiagnostics(state) {} } }
        assertEquals(7.0, reading.value, 0.0)
    }

    private fun assertPresented(vararg expected: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            instrumentation.runOnMainSync { activity.setContent(content = content) }
            val until = SystemClock.elapsedRealtime() + 10_000
            var shown = false
            while (!shown && SystemClock.elapsedRealtime() < until) {
                val window = instrumentation.uiAutomation.rootInActiveWindow
                val visible = mutableListOf<String>()
                fun collect(node: android.view.accessibility.AccessibilityNodeInfo) {
                    node.text?.toString()?.let(visible::add)
                    for (i in 0 until node.childCount) node.getChild(i)?.let(::collect)
                }
                if (window?.packageName == instrumentation.targetContext.packageName) collect(window)
                shown = expected.all { text -> visible.any { text in it } }
                if (!shown) SystemClock.sleep(200)
            }
            assertTrue("La interfaz debe mostrar los datos observados", shown)
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }
}
