package com.ingenierosweb.jumper.infrastructure

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.application.BackgroundEnvironment

object AndroidBackgroundReadiness {
    fun collect(context: Context, state: AppState): BackgroundEnvironment {
        val connectAllowed = granted(context, Manifest.permission.BLUETOOTH_CONNECT)
        val location = context.getSystemService(LocationManager::class.java)
        val presence = state.presenceRegistration?.takeIf { it.address.equals(state.linkedAddress, ignoreCase = true) }
        return BackgroundEnvironment(
            autoEnabled = state.autoStart,
            paused = state.monitoringPaused,
            adapterLinked = !state.linkedAddress.isNullOrBlank(),
            associated = associated(context, state.linkedAddress),
            bluetoothPermission = connectAllowed && granted(context, Manifest.permission.BLUETOOTH_SCAN),
            bluetoothEnabled = connectAllowed && bluetoothEnabled(context),
            fineLocation = granted(context, Manifest.permission.ACCESS_FINE_LOCATION),
            backgroundLocation = granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION),
            locationEnabled = location?.isLocationEnabled == true && location.isProviderEnabled(LocationManager.GPS_PROVIDER),
            notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
            batteryUnrestricted = context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true,
            presenceRegistered = presence?.registered == true,
            presenceIssue = presence?.detail,
        )
    }

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun bluetoothEnabled(context: Context): Boolean = try {
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    } catch (_: SecurityException) {
        // A permission can be revoked between checking it and reading the adapter.
        false
    }

    private fun associated(context: Context, address: String?): Boolean {
        if (address.isNullOrBlank() || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)) return false
        val manager = context.getSystemService(CompanionDeviceManager::class.java) ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= 33) manager.myAssociations.any {
                it.deviceMacAddress?.toString()?.equals(address, ignoreCase = true) == true
            } else {
                @Suppress("DEPRECATION")
                manager.associations.any { it.equals(address, ignoreCase = true) }
            }
        } catch (_: SecurityException) {
            false
        }
    }
}
