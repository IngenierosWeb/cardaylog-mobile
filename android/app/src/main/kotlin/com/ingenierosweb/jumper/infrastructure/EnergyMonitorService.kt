package com.ingenierosweb.jumper.infrastructure

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ingenierosweb.jumper.JumperApplication
import com.ingenierosweb.jumper.MainActivity
import com.ingenierosweb.jumper.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest

/** Energy capture remains independent of an OBD session or a running engine. */
class EnergyMonitorService : Service() {
    companion object {
        private const val CHANNEL = "energy"
        private const val NOTIFICATION = 2
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val applicationState get() = application as JumperApplication
    private var monitor: Job? = null
    private val lease by lazy { ObservationLeaseStore(this, "energy") }
    private val createdElapsedMs = android.os.SystemClock.elapsedRealtime()
    private var lastReadingElapsedMs = 0L
    private var lastReadingVehicleId: String? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Batería y solar", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!energyBluetoothGranted(this)) {
            applicationState.repository.feedback("Concede Bluetooth para registrar batería y solar")
            // No connectedDevice promotion is legal without the permission. Stop all pending
            // starts, including a newer startId which stopSelfResult(startId) would leave alive.
            stopSelf()
            return START_NOT_STICKY
        }
        val selected = applicationState.energy.automaticVehicle()
        if (selected == null) {
            applicationState.energy.enabled() // Stop any receiver belonging to the previous selection.
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val notification = notification(selected.name)
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(NOTIFICATION, notification)
        } catch (_: Exception) {
            applicationState.repository.feedback("Android no permitió la captura de energía. Abre CarDayLog y revisa Bluetooth.")
            stopSelf()
            return START_NOT_STICKY
        }
        // Meet the FGS contract before lease I/O or any early expiry return. The receiver
        // preflight avoids normal idle starts; this also covers expiry between dispatch and here.
        if (intent != null && applicationState.repository.state.value.interfaceVisible) lease.rearm()
        if (!applicationState.repository.state.value.interfaceVisible && !lease.open()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (monitor?.isActive != true) monitor = scope.launch {
            applicationState.repository.state.map {
                it.activeVehicle?.let { vehicle -> Triple(vehicle.id, vehicle.name, vehicle.victronPresence) }
            }.distinctUntilChanged().collectLatest {
                // Selection changes cancel the old wait immediately, rather than after the 15s tick.
                while (isActive) {
                    val active = applicationState.energy.enabled()
                    if (active.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return@collectLatest }
                    val owner = applicationState.energy.automaticVehicle() ?: return@collectLatest
                    if (lastReadingVehicleId != owner.id) {
                        lastReadingVehicleId = owner.id
                        lastReadingElapsedMs = 0L
                    }
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(owner.name))
                    val now = android.os.SystemClock.elapsedRealtime()
                    // This counter advances only on verified live packets or new committed GATT blocks,
                    // never restored history, status writes, timeout retries or duplicated blocks.
                    val latest = applicationState.energy.lastActualData.value.takeIf { it >= createdElapsedMs && it <= now } ?: 0L
                    if (latest > lastReadingElapsedMs) {
                        lastReadingElapsedMs = latest
                        lease.realReading(latest)
                    }
                    applicationState.work.energyReceiving(lastReadingElapsedMs > 0 && now - lastReadingElapsedMs < 60_000)
                    if (!applicationState.repository.state.value.interfaceVisible && !lease.open()) {
                        AppDebugLog.record(this@EnergyMonitorService, "energy_idle", "Sin recepción Victron durante diez minutos; configuración conservada y receptor en reposo")
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        break
                    }
                    active.forEach { it.start() }
                    delay(if (applicationState.repository.state.value.interfaceVisible) 15_000
                        else minOf(15_000L, lease.remainingMs().coerceAtLeast(1)))
                }
            }
        }
        return START_STICKY
    }

    private fun notification(vehicleName: String): android.app.Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_vehicle).setContentTitle("$vehicleName \u00b7 Bater\u00eda y solar")
            .setContentText("Datos actuales e hist\u00f3rico Victron \u00b7 sincronizaci\u00f3n autom\u00e1tica").setContentIntent(open)
            .setOngoing(true).setSilent(true).build()
    }

    override fun onBind(intent: Intent?) = null
    override fun onDestroy() {
        scope.cancel()
        applicationState.energy.stopAll()
        applicationState.work.energyReceiving(false)
        super.onDestroy()
    }
}

internal fun energyBluetoothGranted(context: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
