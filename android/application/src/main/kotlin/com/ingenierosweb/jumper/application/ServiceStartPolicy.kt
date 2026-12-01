package com.ingenierosweb.jumper.application

data class ServiceStartPolicy(val foreground: Boolean, val location: Boolean) {
    companion object {
        fun forRequest(action: String?, connectAfterSelect: Boolean = false,
            recording: Boolean = false, locationGranted: Boolean = false): ServiceStartPolicy {
            val foreground = action != "select_vehicle" || connectAfterSelect
            val location = foreground && (recording || action in setOf("observe", "start") ||
                (action == "connect" || action == "select_vehicle" && connectAfterSelect) && locationGranted)
            return ServiceStartPolicy(foreground, location)
        }
    }
}
