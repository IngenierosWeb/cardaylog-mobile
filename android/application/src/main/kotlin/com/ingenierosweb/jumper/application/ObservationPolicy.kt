package com.ingenierosweb.jumper.application

object ObservationPolicy {
    fun shouldObserve(visible: Boolean, automatic: Boolean, paused: Boolean,
        recording: Boolean, readingFaults: Boolean, automaticWindowOpen: Boolean = false): Boolean =
        recording || readingFaults || !paused && (visible || automatic && automaticWindowOpen)

    fun shouldReleaseIdleLink(visible: Boolean, recording: Boolean, readingFaults: Boolean): Boolean = !visible && !recording && !readingFaults
}
