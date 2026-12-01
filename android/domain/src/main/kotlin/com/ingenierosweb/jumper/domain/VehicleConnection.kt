package com.ingenierosweb.jumper.domain

/** A descriptive edit must not interrupt or reassign the current physical connection. */
object VehicleConnection {
    fun matches(expected: Vehicle, current: Vehicle?): Boolean = current != null &&
        expected.id == current.id && expected.vin == current.vin &&
        expected.profile == current.profile && expected.protocol == current.protocol
}
