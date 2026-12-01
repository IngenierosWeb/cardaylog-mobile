package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.TankSettings

class ConfigureTank(private val repository: TankSettingsRepository) {
    fun execute(capacityLiters: Double, sensorTrusted: Boolean, recording: Boolean): TankSettings {
        check(!recording) { "Finaliza el viaje antes de cambiar los ajustes del depósito" }
        require(capacityLiters.isFinite() && capacityLiters in 1.0..500.0) {
            "Indica la capacidad real del depósito, entre 1 y 500 litros"
        }
        return TankSettings(capacityLiters, sensorTrusted).also(repository::save)
    }
}
