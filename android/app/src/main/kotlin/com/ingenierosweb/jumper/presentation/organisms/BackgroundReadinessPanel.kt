package com.ingenierosweb.jumper.presentation.organisms

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.application.*

@Composable internal fun BackgroundReadinessPanel(
    report: BackgroundReadinessReport,
    onFix: (BackgroundRequirement) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val pending = report.checks.filter { it.status != BackgroundStatus.READY }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Segundo plano", style = MaterialTheme.typography.titleLarge)
        Text(when {
            !report.canObserveInBackground -> "Hay requisitos pendientes"
            pending.isNotEmpty() -> "Preparado con recomendaciones"
            else -> "Preparado para observar"
        }, style = MaterialTheme.typography.titleMedium)
        Text("El adaptador debe estar disponible. El fabricante del móvil puede limitar el servicio.",
            style = MaterialTheme.typography.bodySmall)
        (if (expanded) report.checks else pending).forEach { check ->
            BackgroundCheckRow(check, onFix)
        }
        if (report.checks.any { it.status == BackgroundStatus.READY }) {
            TextButton(onClick = { expanded = !expanded },
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { stateDescription = if (expanded) "Expandido" else "Contraído" }) {
                Text(if (expanded) "Ocultar comprobaciones" else "Ver comprobaciones")
            }
        }
    }
}

@Composable private fun BackgroundCheckRow(check: BackgroundCheck, onFix: (BackgroundRequirement) -> Unit) {
    val status = when (check.status) {
        BackgroundStatus.BLOCKED -> "Pendiente"
        BackgroundStatus.WARNING -> "Recomendación"
        BackgroundStatus.READY -> "Listo"
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(when (check.status) {
                BackgroundStatus.BLOCKED -> Icons.Outlined.ErrorOutline
                BackgroundStatus.WARNING -> Icons.Outlined.Info
                BackgroundStatus.READY -> Icons.Outlined.CheckCircleOutline
            }, contentDescription = null, modifier = Modifier.size(20.dp),
                tint = if (check.status == BackgroundStatus.BLOCKED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Text("$status · ${check.label}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        }
        Text(check.detail, style = MaterialTheme.typography.bodySmall)
        check.action?.let { action ->
            OutlinedButton(onClick = { onFix(action) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(when (action) {
                    BackgroundRequirement.AUTO_ENABLE -> "Activar inicio automático"
                    BackgroundRequirement.RESUME -> "Reanudar observación"
                    BackgroundRequirement.PAIR -> "Vincular adaptador"
                    BackgroundRequirement.OBSERVATION -> "Reintentar detección"
                    BackgroundRequirement.BLUETOOTH -> "Revisar Bluetooth"
                    BackgroundRequirement.LOCATION_PERMISSION -> "Permitir ubicación precisa"
                    BackgroundRequirement.BACKGROUND_LOCATION -> "Permitir siempre"
                    BackgroundRequirement.LOCATION_SERVICE -> "Activar ubicación"
                    BackgroundRequirement.NOTIFICATIONS -> "Revisar notificaciones"
                    BackgroundRequirement.BATTERY -> "Revisar batería"
                })
            }
        }
    }
}
