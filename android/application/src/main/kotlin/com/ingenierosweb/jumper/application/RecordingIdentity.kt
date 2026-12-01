package com.ingenierosweb.jumper.application

/** Phone evidence belongs to a recording, even while the ECU identity is being rechecked. */
data class RecordingIdentity(val sessionId: String, val vehicleId: String) {
    fun acceptsPhoneData(activeSessionId: String?, activeVehicleId: String?, recording: Boolean, demo: Boolean): Boolean =
        recording && !demo && sessionId == activeSessionId && vehicleId == activeVehicleId
}
