package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.JumperApplication
import com.ingenierosweb.jumper.application.AppWorkPolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Passive presence and upload draining never authorize continuous diagnostic producers. */
class AppWorkLifecycle(private val app: JumperApplication) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val collector = AppDebugCollector(app)
    private val context = DiagnosticContextPublisher(app)
    private val liveEnergy = MutableStateFlow(false)
    fun energyReceiving(value: Boolean) { liveEnergy.value = value }
    fun start() {
        scope.launch {
            combine(app.repository.state, liveEnergy) { state, energy ->
                AppWorkPolicy.continuous(state.interfaceVisible, state.vehicleSessionActive,
                    state.recording, state.faultsBusy, energy)
            }.distinctUntilChanged().collect { active ->
                if (active) {
                    collector.start(); context.start(); app.remote.start()
                } else {
                    // Stop the producer first so draining the finite remainder cannot restart it.
                    collector.stop(); context.stop(); app.remote.stop()
                }
            }
        }
    }
}
