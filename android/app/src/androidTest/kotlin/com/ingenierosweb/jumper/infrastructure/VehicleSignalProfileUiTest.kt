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

    @Test fun rendersProfileLabelAndDecodedSampleInLiveDiagnostics() {
        val profile = requireNotNull(VehicleSignalProfile.parse(JSONObject(descriptor), vin, ObdProtocol.CAN11_500))
        val reading = requireNotNull(profile.signals.single().decode("7EA 04 62 A0 B1 03", profile.ecu, SystemClock.elapsedRealtime()))
        val state = AppState(identityConfirmed = true, vehicleSessionActive = true, readings = mapOf(reading.key to reading),
            readingSources = mapOf(reading.key to profile.ecu))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            instrumentation.runOnMainSync { activity.setContent { Column { LiveDiagnostics(state) {} } } }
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
                shown = visible.any { "Muestra del perfil" in it } && visible.any { "uds" in it }
                if (!shown) SystemClock.sleep(200)
            }
            assertTrue("La vista de datos en vivo debe mostrar la señal y su unidad", shown)
            assertEquals(7.0, reading.value, 0.0)
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }
}
