package com.ingenierosweb.jumper.presentation.molecules

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import androidx.compose.ui.platform.LocalDensity

@Composable internal fun MetricPair(label: String, value: String, unit: String, secondLabel: String, secondValue: String, secondUnit: String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 280.dp * LocalDensity.current.fontScale) Column {
            Readout(label, value, unit)
            Readout(secondLabel, secondValue, secondUnit)
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Readout(label, value, unit, Modifier.weight(1f))
            Readout(secondLabel, secondValue, secondUnit, Modifier.weight(1f))
        }
    }
}
