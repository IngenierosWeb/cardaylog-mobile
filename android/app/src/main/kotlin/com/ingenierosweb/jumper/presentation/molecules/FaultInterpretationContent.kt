package com.ingenierosweb.jumper.presentation.molecules

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.domain.FaultInterpretation
import com.ingenierosweb.jumper.domain.FaultState

@Composable internal fun FaultCounts(faults: List<FaultInterpretation>) {
    val counts = faults.groupingBy { it.state }.eachCount()
    Text("${counts[FaultState.CURRENT] ?: 0} actuales · ${counts[FaultState.CONFIRMED] ?: 0} confirmados · ${counts[FaultState.PENDING] ?: 0} pendientes",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    Text("${counts[FaultState.HISTORY] ?: 0} históricos · ${counts[FaultState.TEST_INCOMPLETE] ?: 0} pruebas incompletas",
        style = MaterialTheme.typography.bodyMedium)
    counts[FaultState.UNKNOWN]?.let { Text("$it con estado sin determinar", style = MaterialTheme.typography.bodyMedium) }
}

@Composable internal fun FaultInterpretationLine(fault: FaultInterpretation) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("${fault.codeDisplay} · ${fault.statusLabel}", style = MaterialTheme.typography.titleSmall)
        Text(fault.title, style = MaterialTheme.typography.bodyMedium)
        Text(fault.explanation, style = MaterialTheme.typography.bodyMedium)
        Text("${fault.priorityLabel}. ${fault.nextStep}", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (fault.details.isNotEmpty()) Disclosure("Detalle técnico de ${fault.codeDisplay}") {
            fault.details.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
