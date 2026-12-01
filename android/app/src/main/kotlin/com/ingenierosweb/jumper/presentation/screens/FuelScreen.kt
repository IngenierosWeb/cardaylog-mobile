package com.ingenierosweb.jumper.presentation.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import com.ingenierosweb.jumper.application.AppState
import com.ingenierosweb.jumper.presentation.organisms.*
import com.ingenierosweb.jumper.presentation.JourneyActions
import com.ingenierosweb.jumper.presentation.RefuelingActions
import com.ingenierosweb.jumper.presentation.HeaterActions
import com.ingenierosweb.jumper.domain.FuelCosts

@Composable internal fun FuelScreen(state: AppState, journey: JourneyActions, refueling: RefuelingActions, heater: HeaterActions) {
    if (state.activeVehicle?.profile != com.ingenierosweb.jumper.domain.VehicleProfile.JUMPER_DCU102) {
        AutomaticFuelPanel(state, refueling.confirmPetrolEngine)
        HorizontalDivider(Modifier.padding(vertical = 20.dp))
    }
    ConsumptionSegmentPanel(state.consumptionSegment, state.recording, journey.resetConsumptionSegment)
    HorizontalDivider(Modifier.padding(vertical = 20.dp))
    TankPanel(state, journey.stop, journey.configureTank)
    HorizontalDivider(Modifier.padding(vertical = 20.dp))
    ParkedFuelPanel(state.parkedFuel, state.tankSettings.sensorTrusted)
    HorizontalDivider(Modifier.padding(vertical = 20.dp))
    HeaterLogPanel(state, heater)
    HorizontalDivider(Modifier.padding(vertical = 20.dp))
    FuelCalibrationSummary(state.calibration, remember(state.refuels) { FuelCosts.evaluate(state.refuels) })
    HorizontalDivider(Modifier.padding(vertical = 20.dp))
    RefuelForm(state, journey.stop, refueling.addRefuel)
    HorizontalDivider(Modifier.padding(vertical = 20.dp))
    Disclosure("Registros del ajuste de consumo") { RefuelHistory(state, refueling.removeLastRefuel) }
}
