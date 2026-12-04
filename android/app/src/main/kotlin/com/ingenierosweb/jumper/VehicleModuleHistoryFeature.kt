package com.ingenierosweb.jumper

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ingenierosweb.jumper.domain.Vehicle
import com.ingenierosweb.jumper.infrastructure.ModuleHistoryArchive
import com.ingenierosweb.jumper.presentation.organisms.ModuleReportDetails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable internal fun VehicleModuleHistoryFeature(vehicle: Vehicle) {
    val application = LocalContext.current.applicationContext as JumperApplication
    val vin = vehicle.vin
    if (vin == null) {
        Text("El vehículo aún no tiene un VIN confirmado para sus informes.")
        return
    }
    val archive = remember(vehicle.id, vin) {
        ModuleHistoryArchive(application.repository.vehicles.storageContext(vehicle.id), vin)
    }
    val entries by produceState<List<File>?>(null, archive) {
        value = withContext(Dispatchers.IO) { archive.entries() }
    }
    val files = entries
    if (files == null) { LinearProgressIndicator(); return }
    if (files.isEmpty()) { Text("Todavía no hay informes de diagnóstico guardados para este vehículo."); return }
    var index by remember(archive) { mutableIntStateOf(0) }
    val file = files[index]
    val report by produceState<Result<com.ingenierosweb.jumper.domain.ModuleHistoryReport>?>(null, file) {
        value = null
        value = withContext(Dispatchers.IO) { runCatching { archive.open(file) } }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { index-- }, enabled = index > 0) { Text("Más reciente") }
        Text("${index + 1} / ${files.size}", Modifier.padding(top = 12.dp))
        TextButton(onClick = { index++ }, enabled = index < files.lastIndex) { Text("Más antiguo") }
    }
    report?.fold(onSuccess = { ModuleReportDetails(it) }, onFailure = { Text("No se pudo leer este informe local.") })
}
