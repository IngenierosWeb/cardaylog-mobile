package com.ingenierosweb.jumper.application

/** A saved read model never grants permissions to a different physical connection. */
object GarageViewState {
    private val garageOperations = setOf(AppOperation.TRIP_LOAD, AppOperation.VEHICLE_SWITCH)
    private val connectionOperations = setOf(AppOperation.SCAN_FAULTS, AppOperation.TRIP_LOAD)

    fun combine(snapshot: AppState, live: AppState): AppState {
        val id = snapshot.activeVehicle?.id
        val same = id != null && id == live.activeVehicle?.id
        val operations = snapshot.operations.intersect(garageOperations) +
            live.operations.filter { same || it !in connectionOperations }
        return snapshot.copy(
            vehicles = live.vehicles,
            refuels = if (same) live.refuels else snapshot.refuels,
            linkedAddress = live.linkedAddress,
            autoStart = live.autoStart,
            adapterFirmware = live.adapterFirmware,
            adapterFirmwareReadUtc = live.adapterFirmwareReadUtc,
            operations = operations,
            identityConfirmed = same && live.identityConfirmed,
            vehicleSessionActive = same && live.vehicleSessionActive,
            connection = if (same) live.connection else "Sin conexión con esta ficha",
            connectionStatus = if (same) live.connectionStatus else ConnectionStatus(),
            detectedProtocol = live.detectedProtocol.takeIf { same },
            protocolDetectionSource = live.protocolDetectionSource.takeIf { same },
            faultReport = if (same) live.faultReport else snapshot.faultReport,
            moduleHistoryReport = if (same) live.moduleHistoryReport else snapshot.moduleHistoryReport,
            moduleHistorysBusy = same && live.moduleHistorysBusy,
            moduleHistorysError = live.moduleHistorysError.takeIf { same },
            ecuIdentification = if (same) live.ecuIdentification else snapshot.ecuIdentification,
            readings = if (same) live.readings else emptyMap(),
            ecuInventory = if (same) live.ecuInventory else snapshot.ecuInventory,
            readingSources = if (same) live.readingSources else emptyMap(),
            faultsBusy = same && live.faultsBusy,
            faultScanProgress = live.faultScanProgress.takeIf { same },
            lastConnectionProtocol = if (same) live.lastConnectionProtocol else snapshot.lastConnectionProtocol,
            lastConnectionDialect = if (same) live.lastConnectionDialect else snapshot.lastConnectionDialect,
            lastConnectionUtc = if (same) live.lastConnectionUtc else snapshot.lastConnectionUtc,
        )
    }
}
