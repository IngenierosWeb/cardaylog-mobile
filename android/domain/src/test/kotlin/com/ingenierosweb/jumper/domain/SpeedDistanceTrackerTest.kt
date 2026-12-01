package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class SpeedDistanceTrackerTest {
    private fun speed(value: Double, ms: Long) = Reading("speed", value, "km/h", ms)

    @Test fun integratesTrapezoidsAndAcceptsFiveSecondBoundary() {
        val tracker = SpeedDistanceTracker()
        tracker.add(speed(0.0, 0))
        val result = tracker.add(speed(72.0, 5000))
        assertEquals(0.05, result.distanceKm, 0.000000001)
        assertEquals(5.0, result.coveredSeconds, 0.0)
    }

    @Test fun gapsAndBreaksNeverExtrapolateAndPreserveTotals() {
        val tracker = SpeedDistanceTracker()
        tracker.add(speed(36.0, 0))
        tracker.add(speed(36.0, 1000))
        tracker.add(speed(36.0, 220_000))
        assertEquals(DistanceSnapshot(0.01, 1.0), tracker.snapshot)
        tracker.add(speed(36.0, 221_000))
        tracker.breakInterval()
        tracker.add(speed(36.0, 222_000))
        assertEquals(DistanceSnapshot(0.02, 2.0), tracker.snapshot)
    }

    @Test fun invalidReadingsBreakContinuityAndOldReadingsCannotChangeTotals() {
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0, 300.01)) {
            val tracker = SpeedDistanceTracker()
            tracker.add(speed(36.0, 0))
            tracker.add(speed(invalid, 1000))
            tracker.add(speed(36.0, 2000))
            assertEquals(DistanceSnapshot(), tracker.snapshot)
            tracker.add(speed(300.0, 1500))
            tracker.add(speed(36.0, 2000))
            tracker.add(speed(36.0, 3000))
            assertEquals(DistanceSnapshot(0.01, 1.0), tracker.snapshot)
        }
        val tracker = SpeedDistanceTracker()
        tracker.add(speed(36.0, 0))
        tracker.add(speed(36.0, 1000).copy(unit = "mph"))
        tracker.add(speed(36.0, 2000))
        assertEquals(DistanceSnapshot(), tracker.snapshot)
    }

    @Test fun recoverySeedsOnlyTotalsWithoutReusingAnAnchor() {
        val tracker = SpeedDistanceTracker(DistanceSnapshot(12.0, 200.0))
        tracker.add(speed(36.0, 10_000))
        assertEquals(DistanceSnapshot(12.0, 200.0), tracker.snapshot)
        assertEquals(DistanceSnapshot(12.01, 201.0), tracker.add(speed(36.0, 11_000)))
    }

    @Test fun selectionRequires98PercentAndNeverAddsSourcesOrExtrapolates() {
        assertEquals(ConsumptionDistance(8.0, 100.0, "ECU"),
            DistanceForConsumption.pick(DistanceSnapshot(8.0, 100.0), 6.0, 82.0, 100.0))
        assertEquals("GPS", DistanceForConsumption.pick(DistanceSnapshot(8.0, 97.9), 7.0, 98.0, 100.0)!!.source)
        assertNull(DistanceForConsumption.pick(DistanceSnapshot(8.0, 97.9), 7.0, 97.9, 100.0))
        assertNull(DistanceForConsumption.pick(null, 7.0, null, 100.0))
        assertNull(DistanceForConsumption.pick(DistanceSnapshot(8.0, 101.0), 7.0, 82.0, 100.0))
    }

    @Test fun segmentSelectsAfterSubtractingEachIndependentBaseline() {
        val baseline = ConsumptionCounters(2.0, 100.0, 100.0, 100.0, 90.0, 100.0, 100.0)
        val current = ConsumptionCounters(2.4, 106.0, 200.0, 200.0, 98.0, 200.0, 182.0)
        val result = SegmentConsumption.calculate(baseline, current)
        assertEquals(8.0, result.distanceKm!!, 0.0)
        assertEquals(5.0, result.l100Km!!, 0.000000001)
        assertEquals("ECU", result.distanceSource)
        val gps = SegmentConsumption.calculate(baseline, current.copy(ecuCoveredSeconds = 180.0, gpsCoveredSeconds = 200.0))
        assertEquals(6.0, gps.distanceKm!!, 0.0)
        assertEquals("GPS", gps.distanceSource)
        val legacy = SegmentConsumption.calculate(ConsumptionCounters(), ConsumptionCounters(1.0, 10.0, 100.0, 100.0))
        assertEquals(10.0, legacy.distanceKm!!, 0.0)
        assertNull(legacy.l100Km)
        assertNull(legacy.distanceSource)
        assertNull(SegmentConsumption.calculate(baseline, current.copy(ecuDistanceKm = 89.0)).l100Km)
    }

    @Test fun tripKeepsEcuDistanceThrough219SecondTunnelAndAcrossRecovery() {
        val trip = TripRecording("tunnel", 0)
        for (second in 0..300) {
            trip.recordReading(speed(36.0, second * 1000L))
            trip.recordReading(Reading("fuel", 3.6, "l/h", second * 1000L))
            if (second <= 40 || second >= 259) trip.recordGps(GpsSample(second * 1000L, 0.0, second * 10.0 / 111_195.08, 2.0))
        }
        val snapshot = trip.snapshot
        assertEquals(3.0, snapshot.ecuDistance.distanceKm, 0.000000001)
        assertTrue(snapshot.terrain.distanceKm < 1.0)
        assertEquals("ECU", snapshot.consumptionSegment.distanceSource)
        assertEquals(10.0, snapshot.consumptionSegment.l100Km!!, 0.000000001)
        val restored = TripRecording("tunnel", 0, seed = TripRecordingSeed(ecuDistance = snapshot.ecuDistance))
        restored.recordReading(speed(36.0, 301_000))
        assertEquals(snapshot.ecuDistance, restored.snapshot.ecuDistance)
        restored.recordReading(speed(36.0, 302_000))
        restored.breakDistanceInterval()
        restored.recordReading(speed(36.0, 303_000))
        assertEquals(3.01, restored.snapshot.ecuDistance.distanceKm, 0.000000001)
    }

    @Test fun segmentResetSplitsSpeedTrapezoidWithoutLosingWholeTripDistance() {
        val trip = TripRecording("reset", 0)
        trip.recordReading(speed(36.0, 0))
        trip.recordReading(Reading("fuel", 3.6, "l/h", 0))
        trip.resetSegment(2500)
        trip.recordReading(speed(108.0, 5000))
        trip.recordReading(Reading("fuel", 3.6, "l/h", 5000))
        assertEquals(0.1, trip.snapshot.ecuDistance.distanceKm, 0.000000001)
        assertEquals(5.0, trip.snapshot.ecuDistance.coveredSeconds, 0.0)
        assertEquals(0.0375, trip.snapshot.consumptionBaseline.ecuDistanceKm!!, 0.000000001)
        assertEquals(2.5, trip.snapshot.consumptionBaseline.ecuCoveredSeconds!!, 0.0)
        assertEquals(0.0625, trip.snapshot.consumptionSegment.distanceKm!!, 0.000000001)
        assertEquals("ECU", trip.snapshot.consumptionSegment.distanceSource)
    }
}
