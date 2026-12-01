package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class AutoTripLifecycleTest {
    private fun rpm(value: Double, ms: Long) = Reading("rpm", value, "rpm", ms)
    private fun speed(value: Double, ms: Long) = Reading("speed", value, "km/h", ms)
    private fun gps(ms: Long, speed: Double) = GpsSample(ms, 40.0, -3.0, 2.0, speed, 0.2)

    @Test fun realDcu102FramesStartAfterRepeatedMovementWithoutGpsOrAPlayAction() {
        // RX from 2026-11-15 08:52:23.889455Z onward, session ending bac71e (app 0.9.0).
        val frames = listOf(
            Triple(0L, "2130", "84 F1 10 61 30 0F B8 DD"),
            Triple(139L, "2131", "84 F1 10 61 31 02 90 A9"),
            Triple(925L, "2130", "84 F1 10 61 30 10 00 26"),
            Triple(1082L, "2131", "84 F1 10 61 31 03 60 7A"),
            Triple(1892L, "2130", "84 F1 10 61 30 12 B0 D8"),
            Triple(2049L, "2131", "84 F1 10 61 31 04 18 33"),
            Triple(2860L, "2130", "84 F1 10 61 30 17 D0 FD"),
            Triple(3017L, "2131", "84 F1 10 61 31 05 50 6C"),
            Triple(3804L, "2130", "84 F1 10 61 30 1D AC DF"),
            Triple(3961L, "2131", "84 F1 10 61 31 06 98 B5"),
        )
        val detector = AutoTripDetector()
        frames.forEachIndexed { index, (ms, command, response) ->
            val reading = EngineProtocol.decodeAll(command, response, ms).single()
            if (index == 0) assertEquals(1006.0, reading.value, 0.0)
            if (index == 1) assertEquals(5.125, reading.value, 0.0)
            assertEquals(index == frames.lastIndex, detector.recordReading(reading))
        }
    }

    @Test fun leavingTheIdlingVanOnFootWithoutEcuSpeedDoesNotStartATrip() {
        val detector = AutoTripDetector()
        for (ms in 0L..15_000L step 1000L) {
            assertFalse(detector.recordReading(rpm(800.0, ms)))
            assertFalse(detector.recordGps(gps(ms, 5.0)))
        }
    }

    @Test fun aSingleDelayedRpmCannotConfirmMovementThatStartedBeforeTheEngineWasObserved() {
        val detector = AutoTripDetector()
        detector.recordReading(speed(12.0, 0))
        detector.recordReading(rpm(800.0, 3000), 5000)
        assertFalse(detector.recordReading(speed(12.0, 5000)))
        detector.recordReading(rpm(800.0, 6000))
        assertFalse(detector.recordReading(speed(12.0, 6000)))
        detector.recordReading(rpm(800.0, 8000))
        assertTrue(detector.recordReading(speed(12.0, 8000)))
    }

    @Test fun stationaryGpsAfterLosingTheEngineDoesNotAccumulateAnObservedEngineOffStop() {
        val tracker = TripTimingTracker(0)
        tracker.recordReading(rpm(800.0, 0))
        tracker.recordReading(speed(0.0, 0))
        for (ms in 0L..1_900_000L step 5000L) tracker.recordGps(gps(ms, 0.0))
        assertFalse(tracker.shouldFinishAfterLongStop(1_900_000))
        assertEquals(10.0, tracker.snapshot.idleSeconds, 0.0)
        assertEquals(0.0, tracker.snapshot.stoppedSeconds, 0.0)
        assertEquals(1890.0, tracker.snapshot.unknownSeconds, 0.0)
        assertEquals(TripPhase.UNKNOWN, tracker.snapshot.phase)
    }

    @Test fun parkedContactStartupDrivingShortStopPhoneAwayAndReturnKeepOneTimingPartition() {
        val detector = AutoTripDetector()
        for (ms in 0L..5000L step 1000L) {
            assertFalse(detector.recordGps(gps(ms, 0.0)))
            assertFalse(detector.recordReading(rpm(0.0, ms)))
            assertFalse(detector.recordReading(speed(0.0, ms)))
        }
        for (ms in 6000L..9000L step 1000L) {
            assertFalse(detector.recordReading(rpm(800.0, ms)))
            assertFalse(detector.recordReading(speed(0.0, ms)))
        }
        assertFalse(detector.recordReading(speed(20.0, 10_000)))
        detector.recordReading(rpm(900.0, 12_000))
        assertTrue(detector.recordReading(speed(20.0, 13_000)))

        val trip = TripTimingTracker(13_000)
        trip.recordReading(rpm(900.0, 13_000))
        trip.recordReading(speed(20.0, 13_000))
        trip.recordReading(speed(0.0, 18_000))
        trip.recordReading(rpm(0.0, 20_000))
        trip.tick(140_000)
        assertFalse(trip.shouldFinishAfterLongStop(140_000))
        trip.recordReading(rpm(800.0, 140_000))
        trip.recordReading(speed(20.0, 140_000))
        trip.tick(145_000)
        val time = trip.snapshot
        assertEquals(10.0, time.movingSeconds, 0.0)
        assertEquals(2.0, time.idleSeconds, 0.0)
        assertEquals(10.0, time.stoppedSeconds, 0.0)
        assertEquals(110.0, time.unknownSeconds, 0.0)
        assertEquals(132.0, time.movingSeconds + time.idleSeconds + time.stoppedSeconds + time.unknownSeconds, 0.0)
    }

    @Test fun anObservationGapResetsTheThirtyMinuteEngineOffConfirmation() {
        val tracker = TripTimingTracker(0)
        for (ms in 0L..1_790_000L step 5000L) tracker.recordReading(rpm(0.0, ms))
        assertFalse(tracker.shouldFinishAfterLongStop(1_805_000))
        tracker.recordReading(rpm(0.0, 1_805_000))
        assertFalse(tracker.shouldFinishAfterLongStop(1_805_001))
        for (ms in 1_810_000L..3_605_000L step 5000L) tracker.recordReading(rpm(0.0, ms))
        assertTrue(tracker.shouldFinishAfterLongStop(3_605_000))
    }
}
