package com.ingenierosweb.jumper.domain

data class FuelConnectionIdentity(val vin: String, val protocol: String, val dialect: String,
    val ecu: String, val calibration: String) {
    init {
        require(VinIdentity.normalize(vin) == vin)
        require(ObdProtocol.entries.any { it.name == protocol && it != ObdProtocol.AUTO })
        require(dialect in setOf("CLASSIC", "UDS"))
        require(ecu.matches(Regex("[A-F0-9]{2,8}|ELM")))
        require(calibration.length <= 200)
    }
}

