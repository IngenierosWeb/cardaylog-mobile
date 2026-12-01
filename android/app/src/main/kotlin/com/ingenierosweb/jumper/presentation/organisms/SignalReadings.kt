package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import com.ingenierosweb.jumper.application.AppState
import android.os.SystemClock
import androidx.compose.runtime.saveable.rememberSaveable
import com.ingenierosweb.jumper.domain.EngineProtocol
import com.ingenierosweb.jumper.domain.StandardSignalDisplay

@Composable internal fun SignalReadings(state: AppState) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(if (expanded) "Ocultar señales del motor" else "Ver señales del motor (${state.readings.size})")
        Spacer(Modifier.width(6.dp)); Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
    }
    if (expanded) {
        if (state.readings.isEmpty()) Text("Las señales aparecen cuando la centralita responde.", style = MaterialTheme.typography.bodyMedium)
        state.readings.toSortedMap().forEach { (key, reading) ->
            val stale = SystemClock.elapsedRealtime() - reading.elapsedMs !in 0..15_000
            val value = StandardSignalDisplay.value(reading) ?: "${number(reading.value)} ${reading.unit}"
            InfoLine(reading.label ?: StandardSignalDisplay.label(key) ?: EngineProtocol.label(key), "$value${if (stale) " · última lectura" else ""}")
        }
    }
}
