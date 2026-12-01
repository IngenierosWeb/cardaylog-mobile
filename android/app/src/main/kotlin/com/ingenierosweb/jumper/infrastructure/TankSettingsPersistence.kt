package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import com.ingenierosweb.jumper.application.TankSettingsRepository
import com.ingenierosweb.jumper.domain.TankSettings

class TankSettingsPersistence(context: Context) : TankSettingsRepository {
    private val preferences = context.getSharedPreferences("jumper", Context.MODE_PRIVATE)
    override fun load(): TankSettings {
        val capacity = preferences.getString("tank_capacity_liters", null)?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it in 1.0..500.0 }
        return TankSettings(capacity, capacity != null && preferences.getBoolean("tank_sensor_trusted", false))
    }
    override fun save(settings: TankSettings) {
        val capacity = settings.capacityLiters
        require(capacity != null && capacity.isFinite() && capacity in 1.0..500.0) { "Indica la capacidad real del depósito, entre 1 y 500 litros" }
        check(preferences.edit().putString("tank_capacity_liters", capacity.toString())
            .putBoolean("tank_sensor_trusted", settings.sensorTrusted).commit()) { "No se pudieron guardar los ajustes del depósito" }
    }
}
