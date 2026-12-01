package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class TripTimingTest {
    private fun rpm(value: Double, ms: Long) = Reading("rpm", value, "rpm", ms)
    private fun speed(value: Double, ms: Long) = Reading("speed", value, "km/h", ms)
    private fun gps(ms: Long, speed: Double, accuracy: Double = 2.0, speedAccuracy: Double? = 0.2) =
        GpsSample(ms, 40.0, -3.0, accuracy, speed, speedAccuracy)

    @Test fun partitionsMotionIdleAndStoppedTimeWithoutChangingTripDuration() {
        val tracker = TripTimingTracker(0)
        tracker.recordReading(rpm(800.0, 0))
        tracker.recordReading(speed(20.0, 0))
        tracker.recordReading(speed(0.0, 4000))
        tracker.recordReading(rpm(0.0, 7000))
        tracker.tick(9000)
        assertEquals(4.0, tracker.snapshot.movingSeconds, 0.0)
        assertEquals(3.0, tracker.snapshot.idleSeconds, 0.0)
        assertEquals(2.0, tracker.snapshot.stoppedSeconds, 0.0)
        assertEquals(0.0, tracker.snapshot.unknownSeconds, 0.0)
        assertEquals(TripPhase.STOPPED, tracker.snapshot.phase)
    }

    @Test fun aLongGapCountsOnlyTheFreshMovementPrefixAndTheRestAsUnknown() {
        val tracker = TripTimingTracker(0)
        tracker.recordReading(speed(80.0, 1000))
        tracker.tick(60_000)
        assertEquals(10.0, tracker.snapshot.movingSeconds, 0.0)
        assertEquals(50.0, tracker.snapshot.unknownSeconds, 0.0)
        assertEquals(TripPhase.UNKNOWN, tracker.snapshot.phase)
    }

    @Test fun freshStationaryEvidenceBecomesUnknownWhenRpmExpires() {
        val tracker = TripTimingTracker(0)
        tracker.recordReading(rpm(800.0, 0))
        tracker.recordReading(speed(0.0, 5000))
        tracker.tick(20_000)
        assertEquals(5.0, tracker.snapshot.idleSeconds, 0.0)
        assertEquals(0.0, tracker.snapshot.stoppedSeconds, 0.0)
        assertEquals(15.0, tracker.snapshot.unknownSeconds, 0.0)
    }

    @Test fun reliableGpsTakesPriorityAndFallsBackToEcuAtItsExactExpiry() {
        val tracker = TripTimingTracker(0)
        tracker.recordReading(rpm(800.0, 0))
        tracker.recordGps(gps(0, 0.0))
        tracker.recordReading(speed(40.0, 5000))
        tracker.tick(12_000)
        assertEquals(10.0, tracker.snapshot.idleSeconds, 0.0)
        assertEquals(2.0, tracker.snapshot.movingSeconds, 0.0)
        tracker.recordGps(gps(12_000, 0.0, accuracy = 80.0))
        tracker.tick(13_000)
        assertEquals(3.0, tracker.snapshot.movingSeconds, 0.0)
    }

    @Test fun walkingWithThePhoneCannotTurnAnEngineOffStopIntoVehicleMovement() {
        val tracker = TripTimingTracker(0)
        tracker.recordReading(rpm(0.0, 0))
        tracker.recordGps(gps(0, 5.0))
        tracker.tick(5000)
        assertEquals(0.0, tracker.snapshot.movingSeconds, 0.0)
        assertEquals(5.0, tracker.snapshot.unknownSeconds, 0.0)
        tracker.recordGps(gps(12_000, 5.0))
        tracker.tick(15_000)
        assertEquals(0.0, tracker.snapshot.movingSeconds, 0.0)
        assertEquals(15.0, tracker.snapshot.unknownSeconds, 0.0)
        tracker.recordReading(speed(20.0, 15_000))
        tracker.tick(16_000)
        assertEquals(1.0, tracker.snapshot.movingSeconds, 0.0)
    }

    @Test fun longParkingRequiresContinuousObservedStopsAndNeverEndsAnIdlingTrip() {
        val tracker = TripTimingTracker(0)
        for (ms in 0L..1_800_000L step 5000L) {
            tracker.recordReading(rpm(0.0, ms))
            tracker.recordGps(gps(ms, 0.0))
        }
        assertTrue(tracker.shouldFinishAfterLongStop(1_800_000))
        tracker.recordReading(rpm(800.0, 1_800_001))
        assertFalse(tracker.shouldFinishAfterLongStop(1_800_001))
        tracker.recordReading(rpm(0.0, 1_800_002))
        assertFalse(tracker.shouldFinishAfterLongStop(1_800_003))
        assertFalse(tracker.shouldFinishAfterLongStop(4_000_000))
    }

    @Test fun recoveryPreservesCountersAndMakesTheInterruptionUnknown() {
        val seed = TripTimingSnapshot(4.0, 3.0, 2.0, 1.0, TripPhase.MOVING)
        val tracker = TripTimingTracker(1000, seed)
        tracker.tick(31_000)
        assertEquals(4.0, tracker.snapshot.movingSeconds, 0.0)
        assertEquals(3.0, tracker.snapshot.idleSeconds, 0.0)
        assertEquals(2.0, tracker.snapshot.stoppedSeconds, 0.0)
        assertEquals(21.0, tracker.snapshot.unknownSeconds, 0.0)
        assertEquals(TripPhase.UNKNOWN, tracker.snapshot.phase)
        tracker.recordReading(speed(25.0, 31_000))
        tracker.tick(32_000)
        assertEquals(5.0, tracker.snapshot.movingSeconds, 0.0)
    }

    @Test fun delayedAndOutOfOrderEvidenceCannotRewriteElapsedTime() {
        val tracker = TripTimingTracker(0)
        tracker.recordReading(speed(20.0, 5000))
        tracker.recordReading(speed(0.0, 4000), 6000)
        tracker.tick(2000)
        tracker.tick(10_000)
        assertEquals(5.0, tracker.snapshot.movingSeconds, 0.0)
        assertEquals(5.0, tracker.snapshot.unknownSeconds, 0.0)
        tracker.recordGps(gps(0, 90.0), 20_000)
        tracker.tick(25_000)
        assertEquals(10.0, tracker.snapshot.movingSeconds, 0.0)
        assertEquals(15.0, tracker.snapshot.unknownSeconds, 0.0)
    }

    @Test fun automaticStartNeedsRunningEngineAndRepeatedMovementAcrossThreeSeconds() {
        val detector = AutoTripDetector()
        assertFalse(detector.recordReading(rpm(800.0, 0)))
        assertFalse(detector.recordReading(speed(10.0, 0)))
        assertFalse(detector.tick(3000))
        assertFalse(detector.recordReading(speed(10.0, 2999)))
        assertTrue(detector.recordReading(speed(10.0, 3000)))
    }

    @Test fun walkingGpsAndStationaryEngineNeverStartATrip() {
        val walking = AutoTripDetector()
        val idling = AutoTripDetector()
        for (ms in 0L..5000L step 1000L) {
            assertFalse(walking.recordGps(gps(ms, 5.0)))
            assertFalse(idling.recordReading(rpm(800.0, ms)))
            assertFalse(idling.recordReading(speed(0.0, ms)))
            assertFalse(idling.recordGps(gps(ms, 5.0)))
        }
    }

    @Test fun uncertainGpsCannotStartAndLosingEvidenceRestartsTheConfirmationPeriod() {
        val detector = AutoTripDetector()
        detector.recordReading(rpm(800.0, 0))
        detector.recordGps(gps(0, 5.0, speedAccuracy = 3.0))
        assertFalse(detector.recordGps(gps(4000, 5.0, speedAccuracy = 3.0)))
        detector.recordReading(speed(15.0, 20_000))
        detector.recordReading(rpm(800.0, 20_000))
        assertFalse(detector.recordReading(speed(15.0, 22_999)))
        assertTrue(detector.recordReading(speed(15.0, 23_000)))
        assertFalse(detector.tick(40_000))
        assertFalse(detector.recordReading(rpm(800.0, 40_000)))
        assertFalse(detector.recordReading(speed(15.0, 40_000)))
        assertFalse(detector.recordReading(speed(15.0, 42_999)))
        assertTrue(detector.recordReading(speed(15.0, 43_000)))
    }
}
