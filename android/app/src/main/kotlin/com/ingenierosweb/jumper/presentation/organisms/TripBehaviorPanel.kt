package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.domain.ObservedSignal
import com.ingenierosweb.jumper.domain.TripBehavior
import com.ingenierosweb.jumper.presentation.atoms.number
import com.ingenierosweb.jumper.presentation.molecules.InfoLine

@Composable internal fun TripBehaviorPanel(behavior: TripBehavior) {
    Column(Modifier.fillMaxWidth().padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Comportamiento registrado", style = MaterialTheme.typography.titleLarge)
        Text("Calculado con las muestras originales. Mínimo · media · máximo; los huecos no se rellenan.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        BehaviorRange("Revoluciones", behavior.rpm, "rpm", 0)
        BehaviorRange("Refrigerante", behavior.coolant, "°C", 0)
        BehaviorRange("Tensión ECU", behavior.ecuVoltage, "V")
        BehaviorRange("Tensión del adaptador", behavior.adapterVoltage, "V")
        BehaviorRange("Ajuste corto · caliente y lazo cerrado", behavior.shortFuelTrim, "%")
        BehaviorRange("Ajuste largo · caliente y lazo cerrado", behavior.longFuelTrim, "%")
        if (behavior.rpm != null) {
            InfoLine("Episodios entre 0 y 500 rpm", behavior.belowIdleEpisodes.toString())
            InfoLine("Tiempo observado en ese régimen", "${number(behavior.belowIdleSeconds)} s")
            Text("Pueden corresponder a maniobras, arranque o casi calado; no diagnostican por sí solos un fallo de ralentí.", style = MaterialTheme.typography.bodySmall)
        }
        Text("Un pico de tensión o temperatura orienta una comprobación. Estos datos no diagnostican alternador, termostato, embrague o catalizador, ni miden consumo sin una señal de caudal válida.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun BehaviorRange(label: String, signal: ObservedSignal?, unit: String, decimals: Int = 1) {
    if (signal == null) return
    InfoLine(label, "${number(signal.min, decimals)} · ${number(signal.average, decimals)} · ${number(signal.max, decimals)} $unit")
}
