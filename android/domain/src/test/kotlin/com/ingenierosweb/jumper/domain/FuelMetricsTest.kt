package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class FuelMetricsTest {
    @Test fun litersRequirePositiveFiniteCoverageAndKeepObservedZero() {
        listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY).forEach {
            assertNull(observedFuelLiters(0.0, it))
            assertNull(observedFuelLiters(2.0, it))
        }
        assertNull(observedFuelLiters(null, 3.0))
        assertNull(observedFuelLiters(-1.0, 3.0))
        assertEquals(0.0, observedFuelLiters(0.0, 0.1)!!, 0.0)
    }

    @Test fun averageNeedsDistanceAndCoverage() {
        assertNull(averageConsumption(1.0, 0.0, 100.0))
        assertNull(averageConsumption(1.0, 10.0, 79.9))
        assertEquals(10.0, averageConsumption(1.0, 10.0, 80.0)!!, .00001)
    }

    @Test fun stoppedOrMissingGpsNeverProducesLitersPer100Km() {
        assertNull(instantaneousConsumption(1.0, null))
        assertNull(instantaneousConsumption(1.0, 0.0))
        assertNull(instantaneousConsumption(1.0, 4.9))
        assertEquals(10.0, instantaneousConsumption(5.0, 50.0)!!, .00001)
    }

    @Test fun invalidNumbersDoNotBecomePlausibleConsumption() {
        assertNull(instantaneousConsumption(Double.NaN, 50.0))
        assertNull(instantaneousConsumption(-1.0, 50.0))
        assertNull(averageConsumption(1.0, 10.0, Double.POSITIVE_INFINITY))
        assertNull(averageConsumption(-1.0, 10.0, 100.0))
        assertEquals(0.0, fuelCoveragePercent(Double.NaN, 10), .00001)
        assertEquals(0.0, fuelCoveragePercent(10.0, 0), .00001)
        assertEquals(100.0, fuelCoveragePercent(15.0, 10), .00001)
    }
}
