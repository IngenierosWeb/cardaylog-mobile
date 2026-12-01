package com.ingenierosweb.jumper.infrastructure

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.*
import android.location.GnssStatus
import android.location.LocationManager
import android.os.*
import org.json.JSONArray
import org.json.JSONObject

@SuppressLint("MissingPermission")
internal class TripSensors(
    private val context: Context,
    private val sample: (String, Long, JSONObject) -> Unit,
    private val gnss: (Int, Int) -> Unit,
    private val pressure: (Double) -> Unit,
    private val battery: (Int?) -> Unit
) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val location = context.getSystemService(LocationManager::class.java)
    private val last = mutableMapOf<Int, Long>()
    private var lastGnss = 0L
    private var active = false
    private val callback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            if (!active) return
            val used = (0 until status.satelliteCount).count { status.usedInFix(it) }
            gnss(used, status.satelliteCount)
            val now = SystemClock.elapsedRealtime()
            if (now - lastGnss < 5000) return
            lastGnss = now
            val satellites = JSONArray()
            repeat(status.satelliteCount) { i ->
                satellites.put(JSONObject().put("svid", status.getSvid(i)).put("constellation", status.getConstellationType(i))
                    .put("cn0_dbhz", status.getCn0DbHz(i)).put("elevation_deg", status.getElevationDegrees(i))
                    .put("azimuth_deg", status.getAzimuthDegrees(i)).put("used_in_fix", status.usedInFix(i)))
            }
            sample("gnss", now, JSONObject().put("visible", status.satelliteCount).put("used", used).put("satellites", satellites))
        }
    }
    fun start() {
        if (active) return
        active = true; last.clear(); lastGnss = 0
        location.registerGnssStatusCallback(context.mainExecutor, callback)
        for (type in listOf(Sensor.TYPE_PRESSURE, Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE)) {
            manager.getDefaultSensor(type)?.let { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        }
        sample("capabilities", SystemClock.elapsedRealtime(), JSONObject().put("pressure", manager.getDefaultSensor(Sensor.TYPE_PRESSURE) != null)
            .put("accelerometer", manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null).put("gyroscope", manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null))
        sampleBattery()
    }
    fun sampleBattery() {
        if (!active) return
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        battery(percent)
        sample("phone_battery", SystemClock.elapsedRealtime(), JSONObject().put("percent", percent)
            .put("temperature_c", intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
            .put("voltage_mv", intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)).put("status", intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)))
    }
    override fun onSensorChanged(event: SensorEvent) {
        if (!active) return
        val now = event.timestamp / 1_000_000
        if (now - (last[event.sensor.type] ?: 0L) < 1000) return
        last[event.sensor.type] = now
        if (event.sensor.type == Sensor.TYPE_PRESSURE && event.values.firstOrNull()?.isFinite() == true) pressure(event.values[0].toDouble())
        sample("sensor", now, JSONObject().put("type", event.sensor.type).put("name", event.sensor.name)
            .put("accuracy", event.accuracy).put("values", JSONArray(event.values.map { if (it.isFinite()) it else null })))
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    fun stop() {
        active = false
        manager.unregisterListener(this)
        location.unregisterGnssStatusCallback(callback)
    }
}
