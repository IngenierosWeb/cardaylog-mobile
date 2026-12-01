package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import com.ingenierosweb.jumper.application.AppState
import android.os.SystemClock
import kotlinx.coroutines.delay

@Composable internal fun TankPanel(state: AppState, onStop: () -> Unit, onConfigureTank: (Double, Boolean) -> Unit) {
    val clockTick by produceState(SystemClock.elapsedRealtime()) {
        while (true) { value = SystemClock.elapsedRealtime(); delay(1_000) }
    }
    val now = maxOf(clockTick, SystemClock.elapsedRealtime())
    val raw = state.readings["fuel_level"]
    val stale = raw != null && now - raw.elapsedMs !in 0..30_000
    TankLevelReadouts(state.tankLevel, rawPercent = raw?.value ?: state.tankLevel.rawPercent,
        stale = stale && state.recording && state.tankSettings.sensorTrusted)
    if (!state.recording) Text("Sin viaje en curso. Se muestra el último registro disponible.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (stale && (!state.recording || !state.tankSettings.sensorTrusted)) Text("Lectura bruta antigua, sin actualización reciente.",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!state.tankSettings.sensorTrusted) Text("El aforador está desactivado para medir consumo. La lectura bruta se conserva como información; un 0 % no confirma que el depósito esté vacío.",
        Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TankSettingsForm(state, onStop, onConfigureTank)
}
