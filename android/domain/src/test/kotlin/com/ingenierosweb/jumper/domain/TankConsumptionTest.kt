package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class TankConsumptionTest {
    private val trusted = TankSettings(capacityLiters = 80.0, sensorTrusted = true)
    private fun level(percent: Double, seconds: Int, km: Double = 0.0, speed: Double? = 0.0) =
        TankLevelSample(percent, seconds * 1000L, km, speed)
    private fun stable(tracker: TankLevelTracker, percent: Double, seconds: Int, km: Double = 0.0): TankLevelSnapshot {
        tracker.add(level(percent, seconds, km))
        tracker.add(level(percent, seconds + 10, km))
        return tracker.add(level(percent, seconds + 20, km))
    }

    @Test fun fourLitersOverEightKilometersMeansFiftyLitersPerHundred() {
        val result = SegmentConsumption.calculate(ConsumptionCounters(), ConsumptionCounters(4.0, 8.0, 80.0, 100.0, gpsCoveredSeconds = 100.0))
        assertEquals(4.0, result.liters!!, 0.0)
        assertEquals(8.0, result.distanceKm!!, 0.0)
        assertEquals(50.0, result.l100Km!!, 0.000001)
        assertEquals(80.0, result.coveragePercent, 0.000001)
    }

    @Test fun resettingTheBaselineKeepsTripCountersAndIncludesIdleFuel() {
        val current = ConsumptionCounters(10.0, 20.0, 800.0, 1000.0, gpsCoveredSeconds = 1000.0)
        val segment = SegmentConsumption.calculate(ConsumptionCounters(6.0, 12.0, 400.0, 500.0, gpsCoveredSeconds = 500.0), current, true)
        assertEquals(4.0, segment.liters!!, 0.0)
        assertEquals(50.0, segment.l100Km!!, 0.000001)
        assertTrue(segment.calibrated)
        val reset = SegmentConsumption.calculate(current, current)
        assertNull(reset.liters)
        assertNull(reset.l100Km)
        val idle = SegmentConsumption.calculate(current, ConsumptionCounters(10.5, 20.0, 860.0, 1060.0))
        assertEquals(0.5, idle.liters!!, 0.0)
        assertEquals(0.0, idle.distanceKm!!, 0.0)
        assertNull(idle.l100Km)
    }

    @Test fun averageNeedsDistanceAndFuelCoverageButKeepsPartialCounters() {
        for (counters in listOf(ConsumptionCounters(4.0, 0.099, 100.0, 100.0),
            ConsumptionCounters(4.0, 8.0, 79.9, 100.0))) {
            val result = SegmentConsumption.calculate(ConsumptionCounters(), counters)
            assertEquals(4.0, result.liters!!, 0.0)
            assertNotNull(result.distanceKm)
            assertNull(result.l100Km)
        }
        val unobserved = SegmentConsumption.calculate(ConsumptionCounters(), ConsumptionCounters(4.0, 8.0))
        assertNull(unobserved.liters)
        val zero = SegmentConsumption.calculate(ConsumptionCounters(), ConsumptionCounters(0.0, 8.0, 10.0, 10.0))
        assertEquals(0.0, zero.liters!!, 0.0)
        val boundary = SegmentConsumption.calculate(ConsumptionCounters(), ConsumptionCounters(0.01, 0.1, 80.0, 100.0, gpsCoveredSeconds = 98.0))
        assertEquals(10.0, boundary.l100Km!!, 0.000001)
    }

    @Test fun invalidOrReversedCountersAreAbsentRatherThanClampedIntoConsumption() {
        val baseline = ConsumptionCounters(5.0, 10.0, 100.0, 100.0)
        val reversed = SegmentConsumption.calculate(baseline, ConsumptionCounters(4.0, 9.0, 90.0, 90.0))
        assertNull(reversed.liters)
        assertNull(reversed.distanceKm)
        assertNull(reversed.l100Km)
        assertEquals(0.0, reversed.coveragePercent, 0.0)
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            val result = SegmentConsumption.calculate(ConsumptionCounters(), ConsumptionCounters(invalid, 8.0, 100.0, 100.0))
            assertNull(result.liters)
            assertEquals(8.0, result.distanceKm!!, 0.0)
            assertNull(result.l100Km)
        }
        val impossibleCoverage = SegmentConsumption.calculate(ConsumptionCounters(), ConsumptionCounters(4.0, 8.0, 101.0, 100.0))
        assertTrue(impossibleCoverage.coveragePercent <= 100)
        assertNull(impossibleCoverage.l100Km)
    }

    @Test fun interpolatesTheFuelRateAtTheResetCutForThePartialTrapezoid() {
        val portion = SegmentConsumption.fuelBeforeCut(
            Reading("fuel", 3.6, "l/h", 0), Reading("fuel", 7.2, "l/h", 10_000), 5000,
        )!!
        assertEquals(0.00625, portion.liters, 0.000000001)
        assertEquals(5.0, portion.coveredSeconds, 0.0)
    }

    @Test fun constantRatePortionUsesOnlyTimeBeforeTheCut() {
        val portion = SegmentConsumption.fuelBeforeCut(
            Reading("fuel", 3.6, "l/h", 4000), Reading("fuel", 3.6, "l/h", 14_000), 9000,
        )!!
        assertEquals(0.005, portion.liters, 0.000000001)
        assertEquals(5.0, portion.coveredSeconds, 0.0)
    }

    @Test fun acceptsCutsAtBothObservedEndpointsWithoutInventingAnInterval() {
        val previous = Reading("fuel", 3.6, "l/h", 0)
        val next = Reading("fuel", 7.2, "l/h", 10_000)
        assertEquals(FuelPortion(0.0, 0.0), SegmentConsumption.fuelBeforeCut(previous, next, 0))
        val complete = SegmentConsumption.fuelBeforeCut(previous, next, 10_000)!!
        assertEquals(0.015, complete.liters, 0.000000001)
        assertEquals(10.0, complete.coveredSeconds, 0.0)
    }

    @Test fun rejectsMissingInvalidReversedOrDistantFuelIntervalsAndCutsOutsideThem() {
        val previous = Reading("fuel", 3.6, "l/h", 1000)
        val next = Reading("fuel", 7.2, "l/h", 11_000)
        assertNull(SegmentConsumption.fuelBeforeCut(null, next, 6000))
        assertNull(SegmentConsumption.fuelBeforeCut(previous, next.copy(elapsedMs = 121_000), 6000))
        assertNull(SegmentConsumption.fuelBeforeCut(previous, next, 999))
        assertNull(SegmentConsumption.fuelBeforeCut(previous, next, 11_001))
        assertNull(SegmentConsumption.fuelBeforeCut(next, previous, 6000))
        assertNull(SegmentConsumption.fuelBeforeCut(previous, previous, 1000))
        for (invalid in listOf(previous.copy(key = "fuel_injection"), previous.copy(unit = "mm³/i"),
            previous.copy(value = Double.NaN), previous.copy(value = Double.POSITIVE_INFINITY),
            previous.copy(value = -1.0), previous.copy(elapsedMs = -1))) {
            assertNull(SegmentConsumption.fuelBeforeCut(invalid, next, 6000))
        }
        for (invalid in listOf(next.copy(key = "fuel_injection"), next.copy(unit = "mm³/i"),
            next.copy(value = Double.NaN), next.copy(value = Double.POSITIVE_INFINITY), next.copy(value = -1.0))) {
            assertNull(SegmentConsumption.fuelBeforeCut(previous, invalid, 6000))
        }
    }

    @Test fun disabledSensorRetainsRawZeroWithoutCallingTheTankEmpty() {
        val tracker = TankLevelTracker()
        val result = stable(tracker, 0.0, 0)
        assertEquals(0.0, result.rawPercent!!, 0.0)
        assertEquals("Aforador desactivado", result.status)
        assertNull(result.stablePercent)
        assertNull(result.startPercent)
        assertNull(result.usedLiters)
    }

    @Test fun unknownOrInvalidCapacityDoesNotDeriveLiters() {
        for (capacity in listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val tracker = TankLevelTracker(TankSettings(capacity, true))
            stable(tracker, 80.0, 0)
            val result = stable(tracker, 70.0, 100, 10.0)
            assertEquals(70.0, result.rawPercent!!, 0.0)
            assertNull(result.usedLiters)
            assertNull(result.l100Km)
        }
    }

    @Test fun needsThreeReadingsAndTwentySecondsBeforeAcceptingMedianBaseline() {
        val tracker = TankLevelTracker(trusted)
        tracker.add(level(80.0, 0))
        assertNull(tracker.add(level(80.4, 20)).startPercent)
        val accepted = tracker.add(level(79.8, 21))
        assertEquals(80.0, accepted.stablePercent!!, 0.000001)
        assertEquals(80.0, accepted.startPercent!!, 0.000001)
        assertEquals(21_000L, accepted.stableElapsedMs)
        val short = TankLevelTracker(trusted)
        short.add(level(80.0, 0))
        short.add(level(80.0, 5))
        assertNull(short.add(level(80.0, 19)).startPercent)
    }

    @Test fun measuresCapacityTimesTheDropAcrossStopsAndKeepsTheOriginalBaseline() {
        val tracker = TankLevelTracker(trusted)
        stable(tracker, 80.0, 0, 2.0)
        tracker.add(level(75.0, 40, 6.0, 30.0))
        val result = stable(tracker, 75.0, 100, 10.0)
        assertEquals(4.0, result.usedLiters!!, 0.000001)
        assertEquals(8.0, result.distanceKm!!, 0.000001)
        assertEquals(50.0, result.l100Km!!, 0.000001)
        assertEquals(2.0, result.startDistanceKm!!, 0.0)
        assertEquals(10.0, result.endDistanceKm!!, 0.0)
        val later = stable(tracker, 70.0, 200, 18.0)
        assertEquals(80.0, later.startPercent!!, 0.0)
        assertEquals(8.0, later.usedLiters!!, 0.000001)
        assertEquals(50.0, later.l100Km!!, 0.000001)
    }

    @Test fun smallDropsAndInsufficientDistanceDoNotProduceAnAverage() {
        val smallDrop = TankLevelTracker(trusted)
        stable(smallDrop, 80.0, 0)
        val noisy = stable(smallDrop, 79.0, 100, 10.0)
        assertNull(noisy.l100Km)
        val shortDistance = TankLevelTracker(trusted)
        stable(shortDistance, 80.0, 0)
        val result = stable(shortDistance, 78.0, 100, 0.99)
        assertEquals(1.6, result.usedLiters!!, 0.000001)
        assertNull(result.l100Km)
        val boundary = TankLevelTracker(trusted)
        stable(boundary, 80.0, 0)
        assertEquals(160.0, stable(boundary, 78.0, 100, 1.0).l100Km!!, 0.000001)
    }

    @Test fun unstableReadingsCannotBecomeAStableLevel() {
        val tracker = TankLevelTracker(trusted)
        for (second in 0..90 step 10) tracker.add(level(if (second % 20 == 0) 80.0 else 78.0, second))
        assertNull(tracker.snapshot.startPercent)
        stable(tracker, 79.0, 100)
        assertEquals(79.0, tracker.snapshot.startPercent!!, 0.000001)
    }

    @Test fun movementUnknownSpeedAndInvalidReadingsInterruptTheStationaryWindow() {
        val invalidSamples = listOf(level(80.0, 15, speed = 1.01), level(80.0, 15, speed = null),
            level(80.0, 15, speed = Double.NaN), level(80.0, 15, speed = -1.0),
            level(Double.NaN, 15), level(101.0, 15), level(-1.0, 15),
            level(80.0, 15, km = Double.NaN))
        for (invalid in invalidSamples) {
            val tracker = TankLevelTracker(trusted)
            tracker.add(level(80.0, 0))
            tracker.add(level(80.0, 10))
            tracker.add(invalid)
            assertNull(tracker.add(level(80.0, 20)).startPercent)
            tracker.add(level(80.0, 30))
            assertEquals(80.0, tracker.add(level(80.0, 40)).startPercent!!, 0.000001)
        }
    }

    @Test fun longGapsRestartTheWindowAndOutOfOrderSamplesCannotSupplyMissingReadings() {
        val tracker = TankLevelTracker(trusted)
        tracker.add(level(80.0, 0))
        tracker.add(level(80.0, 10))
        tracker.observeMotion(40_000, 0.0)
        assertNull(tracker.add(level(80.0, 41)).startPercent)
        tracker.add(level(80.0, 5))
        tracker.add(level(80.0, 51))
        assertNull(tracker.snapshot.startPercent)
        assertEquals(80.0, tracker.add(level(80.0, 61)).startPercent!!, 0.000001)
    }

    @Test fun motionBetweenFuelReadingsInterruptsTheWindowWithoutSupplyingSyntheticLevels() {
        val tracker = TankLevelTracker(trusted)
        tracker.add(level(80.0, 0))
        tracker.observeMotion(5000, 20.0)
        tracker.observeMotion(9000, 0.0)
        tracker.add(level(80.0, 12))
        assertNull(tracker.add(level(80.0, 24)).startPercent)
        assertEquals(80.0, tracker.add(level(80.0, 32)).startPercent!!, 0.0)
    }

    @Test fun unknownMotionBetweenFuelReadingsAlsoInterruptsTheWindow() {
        for (speed in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            val tracker = TankLevelTracker(trusted)
            tracker.add(level(80.0, 0))
            tracker.observeMotion(5000, speed)
            tracker.observeMotion(9000, 0.0)
            tracker.add(level(80.0, 12))
            assertNull(tracker.add(level(80.0, 24)).startPercent)
            assertEquals(80.0, tracker.add(level(80.0, 32)).startPercent!!, 0.0)
        }
    }

    @Test fun motionKeepsTheLastValidMeasurementAndItsOriginalLevelTimestamp() {
        val tracker = TankLevelTracker(trusted)
        stable(tracker, 80.0, 0)
        val valid = stable(tracker, 75.0, 100, 8.0)
        val moving = tracker.observeMotion(125_000, 20.0)
        assertEquals(valid.usedLiters, moving.usedLiters)
        assertEquals(valid.l100Km, moving.l100Km)
        assertEquals(valid.startPercent, moving.startPercent)
        assertEquals(valid.rawPercent, moving.rawPercent)
        assertEquals(valid.stableElapsedMs, moving.stableElapsedMs)
        assertTrue(moving.status.contains("movimiento", ignoreCase = true))
        val unknown = tracker.observeMotion(130_000, null)
        assertEquals(valid.usedLiters, unknown.usedLiters)
        assertEquals(valid.stableElapsedMs, unknown.stableElapsedMs)
    }

    @Test fun oldMotionCannotResetANewerWindowAndOldLevelsCannotFollowNewerMotion() {
        val oldMotion = TankLevelTracker(trusted)
        oldMotion.add(level(80.0, 0))
        oldMotion.add(level(80.0, 10))
        oldMotion.observeMotion(5000, 20.0)
        assertEquals(80.0, oldMotion.add(level(80.0, 20)).startPercent!!, 0.0)

        val tracker = TankLevelTracker(trusted)
        tracker.add(level(80.0, 0))
        tracker.add(level(80.0, 10))
        val moving = tracker.observeMotion(15_000, 20.0)
        assertEquals(moving, tracker.add(level(50.0, 12)))
        assertEquals(moving, tracker.observeMotion(14_000, 0.0))
        tracker.observeMotion(19_000, 0.0)
        tracker.add(level(80.0, 20))
        tracker.add(level(80.0, 30))
        assertNull(tracker.snapshot.startPercent)
        assertEquals(80.0, tracker.add(level(80.0, 40)).startPercent!!, 0.0)
    }

    @Test fun aTwoPointIncreaseSuspendsConsumptionUntilANewTrackerIsCreated() {
        val tracker = TankLevelTracker(trusted)
        stable(tracker, 50.0, 0)
        assertNotNull(stable(tracker, 45.0, 100, 8.0).usedLiters)
        val increase = stable(tracker, 52.0, 200, 10.0)
        assertNull(increase.usedLiters)
        assertNull(increase.l100Km)
        assertTrue(increase.status.contains("reinicia", ignoreCase = true))
        val suspended = stable(tracker, 40.0, 300, 20.0)
        assertNull(suspended.usedLiters)
        assertNull(suspended.l100Km)
        val restarted = TankLevelTracker(trusted)
        assertNull(stable(restarted, 40.0, 300, 20.0).usedLiters)
        assertEquals(1.6, stable(restarted, 38.0, 400, 21.0).usedLiters!!, 0.000001)
    }

    @Test fun recoveryOrStartingInMotionRequiresANewStationaryBaseline() {
        val tracker = TankLevelTracker(trusted)
        tracker.add(level(60.0, 100, 100.0, 50.0))
        tracker.add(level(55.0, 200, 120.0, 50.0))
        assertNull(tracker.snapshot.startPercent)
        val firstStop = stable(tracker, 55.0, 300, 120.0)
        assertEquals(55.0, firstStop.startPercent!!, 0.0)
        assertNull(firstStop.usedLiters)
        assertNull(firstStop.l100Km)
    }

    @Test fun reversedDistanceNeverProducesAnArtificialPositiveConsumptionSegment() {
        val tracker = TankLevelTracker(trusted)
        stable(tracker, 80.0, 0, 10.0)
        val prior = tracker.snapshot
        tracker.add(level(75.0, 15, 20.0)) // out of order
        assertEquals(prior, tracker.snapshot)
        val invalid = stable(tracker, 75.0, 100, 9.0)
        assertNull(invalid.usedLiters)
        assertNull(invalid.l100Km)
    }

    @Test fun longDenseParkingWindowsRemainUsableAndRejectTheirFullSpread() {
        val tracker = TankLevelTracker(trusted)
        repeat(20_001) { ms -> tracker.add(TankLevelSample(80.0, ms.toLong(), 0.0, 0.0)) }
        assertEquals(80.0, tracker.snapshot.startPercent!!, 0.0)
        val noisy = TankLevelTracker(trusted)
        repeat(20_001) { ms -> noisy.add(TankLevelSample(if (ms % 1000 == 0) 82.0 else 80.0, ms.toLong(), 0.0, 0.0)) }
        assertNull(noisy.snapshot.startPercent)
    }
}
