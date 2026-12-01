package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*

interface ParkedFuelRepository {
    fun load(): ParkedFuelSnapshot?
    fun save(snapshot: ParkedFuelSnapshot)
}

/** Retains only stable evidence across processes; Android and file formats stay outside. */
class ObserveParkedFuel(private val repository: ParkedFuelRepository, private var settings: TankSettings) {
    private var tracker = ParkedFuelTracker(settings, repository.load() ?: ParkedFuelSnapshot())
    val snapshot: ParkedFuelSnapshot
        @Synchronized get() = tracker.snapshot

    @Synchronized fun recordReading(reading: Reading, odometer: Reading?, speed: Reading?, utc: String,
        nowMs: Long = reading.elapsedMs): ParkedFuelSnapshot {
        val before = tracker.snapshot
        val after = tracker.recordReading(reading, odometer, speed, utc, nowMs)
        if (before.baseline != after.baseline || before.lastChange != after.lastChange) repository.save(after)
        return after
    }

    @Synchronized fun configure(settings: TankSettings): ParkedFuelSnapshot {
        if (this.settings == settings) return snapshot
        this.settings = settings
        tracker = ParkedFuelTracker(settings, snapshot.copy(baseline = null))
        return snapshot.also(repository::save)
    }

    @Synchronized fun afterRefuel(): ParkedFuelSnapshot = tracker.reset().also(repository::save)
}
