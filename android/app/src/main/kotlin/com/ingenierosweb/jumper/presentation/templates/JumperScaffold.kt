package com.ingenierosweb.jumper.presentation.templates

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.presentation.atoms.*
import com.ingenierosweb.jumper.presentation.molecules.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment

@Composable internal fun JumperScaffold(
    tab: Int, selectedTripId: String?, status: String, snackbar: SnackbarHostState,
    connectionPanel: @Composable () -> Unit = {}, onTabSelected: (Int) -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    val scroll = key(tab, selectedTripId) { rememberScrollState() }
    Scaffold(containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.background, tonalElevation = 0.dp) {
                listOf("Garaje" to Icons.Outlined.DirectionsCar, "Viaje" to Icons.Outlined.Route,
                    "Historial" to Icons.Outlined.History, "Diagnóstico" to Icons.Outlined.Tune).forEachIndexed { index, item ->
                    NavigationBarItem(selected = tab == index, onClick = { onTabSelected(index) }, icon = { Icon(item.second, null) }, label = { Text(item.first) })
                }
            }
        }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            connectionPanel()
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 24.dp)) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(when(tab) { 0 -> "Garaje"; 1 -> "Tu viaje"; 2 -> "Historial del vehículo"; else -> "Diagnóstico" }, style = MaterialTheme.typography.headlineMedium)
                }
            }
            Spacer(Modifier.height(16.dp))
            content()
            Spacer(Modifier.height(24.dp))
            }
        }
    }
}
