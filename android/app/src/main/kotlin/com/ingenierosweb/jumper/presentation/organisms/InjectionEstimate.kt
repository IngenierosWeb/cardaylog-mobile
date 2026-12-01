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
import androidx.compose.runtime.saveable.rememberSaveable

@Composable internal fun InjectionEstimate(liters: Double?, coverage: Double?, fuelLph: Double? = null, live: Boolean = false) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 48.dp)) {
        Text("Contraste por inyección (experimental)", Modifier.weight(1f))
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
    }
    if (expanded) {
        if (live) InfoLine("Caudal estimado reciente", "${number(fuelLph)} l/h")
        InfoLine("Litros por inyección", liters?.let { "${number(it, 2)} l" } ?: "Sin datos registrados")
        InfoLine("Cobertura de esta estimación", coverage?.let { "${number(it, 0)} % del tiempo" } ?: "Sin datos registrados")
        Text("Se calcula con la cantidad inyectada y las revoluciones que informa el mismo motor. Es otra estimación, no una medida independiente; necesita contrastarse con repostajes reales.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
