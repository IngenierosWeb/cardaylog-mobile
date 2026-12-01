package com.ingenierosweb.jumper.presentation.molecules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.domain.Vehicle

@Composable internal fun GarageVehicleRow(vehicle: Vehicle, connected: Boolean, enabled: Boolean, onOpen: () -> Unit) {
    ListItem(
        headlineContent = { Text(vehicle.name, style = MaterialTheme.typography.titleMedium) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(listOf(vehicle.make, vehicle.model, vehicle.year).filter(String::isNotBlank).joinToString(" · ")
                    .ifBlank { "Ficha pendiente de completar" })
                Text(if (connected) "Conectado ahora" else if (vehicle.owned) "Propio" else "Visita",
                    color = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium)
            }
        },
        leadingContent = { Icon(Icons.Outlined.DirectionsCar, null) },
        trailingContent = { Icon(Icons.Outlined.ChevronRight, "Abrir ficha de ${vehicle.name}") },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp).clickable(enabled = enabled, onClick = onOpen))
}
