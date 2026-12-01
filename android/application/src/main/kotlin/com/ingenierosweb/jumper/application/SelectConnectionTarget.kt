package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.ObdProtocol
import com.ingenierosweb.jumper.domain.Vehicle
import com.ingenierosweb.jumper.domain.VehicleProfile

data class VehicleConnectionTarget(val profile: VehicleProfile, val protocol: ObdProtocol)

object SelectConnectionTarget {
    fun forRequest(active: Vehicle?, otherVehicle: Boolean): VehicleConnectionTarget? =
        if (otherVehicle) VehicleConnectionTarget(VehicleProfile.STANDARD, ObdProtocol.AUTO)
        else active?.let { VehicleConnectionTarget(it.profile, it.protocol) }
}
