package com.ingenierosweb.jumper.presentation

import com.ingenierosweb.jumper.domain.HeaterUsageDraft
import com.ingenierosweb.jumper.domain.VehicleDraft

data class VehicleActions(val pair: () -> Unit, val connect: () -> Unit)

data class JourneyActions(
    val start: () -> Unit, val stop: () -> Unit,
    val configureTank: (Double, Boolean) -> Unit,
    val resetConsumptionSegment: () -> Unit
)

data class RefuelingActions(
    val addRefuel: (Double, Double, Boolean, Double?, Boolean) -> Unit,
    val removeLastRefuel: () -> Unit,
    val confirmPetrolEngine: (Int) -> Unit = {}
)

data class HeaterActions(
    val save: (HeaterUsageDraft, String?) -> Unit,
    val remove: (String) -> Unit
)

data class HistoryActions(
    val openTrip: (String) -> Unit, val closeTrip: () -> Unit,
    val exportTrip: (String) -> Unit, val save: () -> Unit,
    val loadMap: () -> Unit = {}
)

data class DiagnosticsActions(
    val save: () -> Unit, val share: () -> Unit, val settings: () -> Unit,
    val automatic: (Boolean) -> Unit, val note: (String) -> Unit, val dismiss: () -> Unit, val scanFaults: () -> Unit = {},
    val repairBackground: (com.ingenierosweb.jumper.application.BackgroundRequirement) -> Unit = {}
)

data class AppActions(
    val vehicle: VehicleActions,
    val journey: JourneyActions,
    val refueling: RefuelingActions,
    val heater: HeaterActions,
    val history: HistoryActions,
    val diagnostics: DiagnosticsActions,
    val management: VehicleManagementActions = VehicleManagementActions(),
    val energy: EnergyActions = EnergyActions(),
    val archive: ArchiveActions = ArchiveActions()
)

data class EnergyActions(
    val save: (String, String, com.ingenierosweb.jumper.domain.VictronDeviceKind, String) -> Unit = { _, _, _, _ -> },
    val remove: (String) -> Unit = {},
    val enabled: (Boolean) -> Unit = {},
    val refresh: () -> Unit = {},
    val importHistory: (com.ingenierosweb.jumper.domain.VictronDeviceKind, String) -> Unit = { _, _ -> }
)

data class ArchiveActions(
    val configure: (String, String, Boolean) -> Unit = { _, _, _ -> },
    val send: () -> Unit = {},
    val cancel: () -> Unit = {}
)

data class VehicleManagementActions(
    val inspectOther: () -> Unit = {},
    val save: (VehicleDraft, String?) -> Unit = { _, _ -> },
    val select: (String) -> Unit = {},
    val lookupVin: () -> Unit = {},
    val disconnect: () -> Unit = {},
    val confirm: (String, String?, VehicleDraft?) -> Unit = { _, _, _ -> },
    val canAssociate: (String) -> Boolean = { false }
)
