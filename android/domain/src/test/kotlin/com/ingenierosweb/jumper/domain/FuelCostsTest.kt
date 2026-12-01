package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class FuelCostsTest {
    private fun fill(id: Int, km: Double, liters: Double, full: Boolean, price: Double? = null) =
        RefuelEntry(id.toString(), "2026-11-%02dT12:00:00Z".format(id), km, liters, full, pricePerLiterEur = price)

    @Test fun spendingIncludesOnlyPricedEntriesAndReportsCoverage() {
        val status = FuelCosts.evaluate(listOf(fill(1, 1000.0, 50.0, true), fill(2, 1100.0, 20.0, false, 1.5)))
        assertEquals(30.0, status.recordedCostEur, 0.000001)
        assertEquals(1, status.pricedRefuels)
        assertEquals(2, status.totalRefuels)
        assertNull(status.lastPeriodEurPer100Km)
    }

    @Test fun closedPeriodExcludesOpeningTankAndIncludesPartialsAtTheirOwnPrice() {
        val status = FuelCosts.evaluate(listOf(fill(1, 1000.0, 60.0, true, 9.0),
            fill(2, 1200.0, 20.0, false, 1.5), fill(3, 1500.0, 30.0, true, 2.0)))
        assertEquals(630.0, status.recordedCostEur, 0.000001)
        assertEquals(90.0, status.lastPeriodCostEur!!, 0.000001)
        assertEquals(18.0, status.lastPeriodEurPer100Km!!, 0.000001)
        assertEquals(500.0, status.lastPeriodKm!!, 0.000001)
    }

    @Test fun missingPriceAndZeroDistanceCannotInventCostPerDistance() {
        val incomplete = FuelCosts.evaluate(listOf(fill(1, 1000.0, 60.0, true, 1.5),
            fill(2, 1200.0, 20.0, false), fill(3, 1500.0, 30.0, true, 2.0)))
        assertNull(incomplete.lastPeriodCostEur)
        assertNull(incomplete.lastPeriodEurPer100Km)
        assertEquals(1, incomplete.lastPeriodPricedRefuels)
        assertEquals(2, incomplete.lastPeriodRefuels)
        assertNull(FuelCosts.evaluate(listOf(fill(1, 1000.0, 60.0, true),
            fill(2, 1000.0, 20.0, true, 1.5))).lastPeriodEurPer100Km)
    }

    @Test fun priceAndOdometerProvenanceAreValidatedWithoutRejectingLegacyEntries() {
        val legacy = fill(1, 1000.0, 60.0, true)
        assertNull(FuelCalibration.validate(emptyList(), legacy))
        for (price in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY))
            assertNotNull(FuelCalibration.validate(emptyList(), legacy.copy(pricePerLiterEur = price)))
        assertNotNull(FuelCalibration.validate(emptyList(), legacy.copy(odometerSource = "gps")))
        assertNotNull(FuelCalibration.validate(emptyList(), legacy.copy(odometerSource = "ecu")))
        assertNull(FuelCalibration.validate(emptyList(), legacy.copy(odometerSource = "ecu", odometerReadingUtc = "2026-11-01T11:59:00Z")))
        assertNotNull(FuelCalibration.validate(emptyList(), legacy.copy(odometerSource = "ecu", odometerReadingUtc = "2026-11-01T12:01:00Z")))
    }
}
