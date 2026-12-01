package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class VehicleEquipmentTest {
    @Test fun aNewVehicleHasNoConfirmedEquipmentOrInheritedFuelSource() {
        val draft = VehicleDraft("Visita")
        assertEquals(EquipmentPresence.UNKNOWN, draft.heaterPresence)
        assertEquals(EquipmentPresence.UNKNOWN, draft.victronPresence)
        assertEquals(HeaterFuelSupply.UNKNOWN, draft.heaterFuelSupply)
        assertFalse(draft.heaterPresent)
    }

    @Test fun legacyHeaterPresenceIsPreservedWithoutAssumingTheFuelTank() {
        val vehicle = Vehicle("own", "Vehículo de prueba", heaterPresent = true)
        assertEquals(EquipmentPresence.PRESENT, vehicle.heaterPresence)
        assertEquals(HeaterFuelSupply.UNKNOWN, vehicle.heaterFuelSupply)
        assertEquals(EquipmentPresence.UNKNOWN, vehicle.victronPresence)
    }

    @Test fun absentVictronAndPresentDieselHeaterAreIndependent() {
        val vehicle = Vehicle("mercedes", "Sprinter", heaterPresent = true,
            heaterPresence = EquipmentPresence.PRESENT, victronPresence = EquipmentPresence.ABSENT,
            heaterFuelSupply = HeaterFuelSupply.SEPARATE_TANK)
        val other = Vehicle("new", "Otro")
        assertEquals(EquipmentPresence.ABSENT, vehicle.victronPresence)
        assertEquals(EquipmentPresence.PRESENT, vehicle.heaterPresence)
        assertEquals(EquipmentPresence.UNKNOWN, other.heaterPresence)
        assertEquals(EquipmentPresence.UNKNOWN, other.victronPresence)
        assertFalse(vehicle.auxiliaryFuelConsumerPresent)
        assertTrue(Vehicle("own", "Vehículo de prueba", heaterPresent = true).auxiliaryFuelConsumerPresent)
        assertFalse(Vehicle("absent", "Sin calefacción", heaterPresent = true,
            heaterPresence = EquipmentPresence.ABSENT).auxiliaryFuelConsumerPresent)
        assertTrue(Vehicle("present", "Con calefacción", heaterPresence = EquipmentPresence.PRESENT).auxiliaryFuelConsumerPresent)
    }
}
