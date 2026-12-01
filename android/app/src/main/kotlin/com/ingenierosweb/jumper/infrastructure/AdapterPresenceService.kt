package com.ingenierosweb.jumper.infrastructure

import android.annotation.SuppressLint
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.ingenierosweb.jumper.JumperApplication
import com.ingenierosweb.jumper.application.PresenceRegistration

class AdapterPresenceService : CompanionDeviceService() {
    @Deprecated("String callback retained for Android 12 through 15")
    override fun onDeviceAppeared(address: String) {
        val repository = (application as JumperApplication).repository
        if (!repository.state.value.autoStart || repository.state.value.monitoringPaused ||
            !repository.state.value.linkedAddress.equals(address, ignoreCase = true)) return
        if (!ObservationLeaseStore(this).appeared(address)) return
        if ((application as JumperApplication).energy.enabled().isNotEmpty()) runCatching {
            ObservationLeaseStore(this, "energy").rearm()
            ContextCompat.startForegroundService(this, Intent(this, EnergyMonitorService::class.java))
        }
        repository.update { it.copy(presenceRegistration = PresenceRegistration(address, true, "Presencia comunicada por Android")) }
        runCatching {
            ContextCompat.startForegroundService(this, Intent(this, TripService::class.java).setAction(TripService.AUTO))
        }.onFailure { repository.error("Android no ha permitido el inicio automático. Abre CarDayLog.", it) }
    }
    @Deprecated("String callback retained for Android 12 through 15")
    override fun onDeviceDisappeared(address: String) {
        ObservationLeaseStore(this).disappeared(address)
    }
}
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val repository = (context.applicationContext as JumperApplication).repository
        if (repository.state.value.autoStart && !repository.state.value.monitoringPaused) observeAdapter(context, repository)
        val app = context.applicationContext as JumperApplication
        app.cloud.start()
        runCatching {
            resumeEnergyAfterRestart(context, app.energy.enabled().isNotEmpty())
        }.onFailure { repository.feedback("Abre CarDayLog para reanudar batería y solar tras reiniciar el móvil") }
    }
}

/** A restart is not new activity: never create a foreground obligation for an expired window. */
internal fun resumeEnergyAfterRestart(context: Context, configured: Boolean,
    requestStart: () -> Unit = {
        ContextCompat.startForegroundService(context, Intent(context, EnergyMonitorService::class.java))
    }): Boolean {
    if (!configured || !energyBluetoothGranted(context) || !ObservationLeaseStore(context, "energy").open()) return false
    requestStart()
    return true
}

@SuppressLint("MissingPermission")
fun observeAdapter(context: Context, repository: AppRepository) {
    if (repository.state.value.monitoringPaused) return
    val address = repository.state.value.linkedAddress ?: return
    runCatching {
        @Suppress("DEPRECATION")
        checkNotNull(context.getSystemService(CompanionDeviceManager::class.java)) { "Este Android no ofrece asociación de dispositivos" }
            .startObservingDevicePresence(address)
        repository.update { state -> if (!state.linkedAddress.equals(address, true)) state
            else state.copy(presenceRegistration = PresenceRegistration(address, true)) }
        repository.store.event("presence", "Observación del adaptador activada")
    }.onFailure { failure ->
        repository.update { state -> if (!state.linkedAddress.equals(address, true)) state else state.copy(
            presenceRegistration = PresenceRegistration(address, false, "Android no aceptó la observación: ${failure.message.orEmpty()}")) }
        repository.error("No se pudo activar la detección automática. Revisa Segundo plano en Diagnóstico.", failure)
    }
}
