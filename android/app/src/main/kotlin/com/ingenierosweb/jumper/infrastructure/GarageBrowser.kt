package com.ingenierosweb.jumper.infrastructure

import com.ingenierosweb.jumper.application.AppOperation
import com.ingenierosweb.jumper.application.AppState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Read-side vehicle navigation never replaces the live session's repository or writer. */
class GarageBrowser(private val repository: AppRepository, private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow<AppState?>(null)
    val state: StateFlow<AppState?> = mutable.asStateFlow()

    fun saveHeater(draft: com.ingenierosweb.jumper.domain.HeaterUsageDraft, entryId: String?) =
        edit(AppOperation.HEATER_SAVE) { id -> repository.saveGarageHeater(id, draft, entryId) }

    fun removeHeater(entryId: String) = edit(AppOperation.HEATER_DELETE) { id -> repository.removeGarageHeater(id, entryId) }

    fun note(message: String) = edit(AppOperation.NOTE_SAVE) { id ->
        val context = repository.vehicles.storageContext(id)
        DiagnosticStore(context).event("user_note", message)
    }

    private fun edit(operation: AppOperation, action: (String) -> Unit) {
        val id = selectedId ?: return
        if (!repository.beginOperation(operation)) return
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action(id) }
                if (selectedId == id) refresh()
                repository.feedback("Guardado en la ficha de ${repository.vehicles.get(id)?.name.orEmpty()}")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { repository.feedback(error.message ?: "No se pudo guardar en esta ficha") }
            finally { repository.endOperation(operation) }
        }
    }
    @Volatile var selectedId: String? = null
        private set
    private var selectionRevision = 0L
    private var tripRevision = 0L
    private var mapRevision = 0L
    private var selectionJob: Job? = null
    private var tripJob: Job? = null
    private var mapJob: Job? = null
    private var selectedStore: DiagnosticStore? = null

    @Synchronized fun select(id: String) {
        val vehicle = repository.vehicles.get(id) ?: run {
            repository.feedback("No se encontró ese vehículo en el garaje.")
            return
        }
        invalidate()
        selectedId = id
        val revision = selectionRevision
        mutable.value = withConnection(AppState(activeVehicle = vehicle, vehicles = repository.vehicles.all(),
            operations = setOf(AppOperation.VEHICLE_SWITCH)), id)
        selectionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val (snapshot, store) = runInterruptible(Dispatchers.IO) {
                    val context = repository.vehicles.storageContext(id)
                    repository.garageSnapshot(id) to DiagnosticStore(context, TankSettingsPersistence(context))
                }
                synchronized(this@GarageBrowser) {
                    if (current(id, revision)) {
                        selectedStore = store
                        mutable.value = withConnection(snapshot, id)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                publish(id, revision) { it.copy(operations = emptySet(),
                    message = "No se pudo cargar la ficha. Vuelve al garaje e inténtalo de nuevo.", messageRevision = it.messageRevision + 1) }
            }
        }
    }

    @Synchronized fun refresh() { selectedId?.let(::select) }

    @Synchronized fun clear() {
        invalidate()
        selectedId = null
        mutable.value = null
    }

    @Synchronized fun storeForSelection(): DiagnosticStore? = selectedStore

    @Synchronized fun openTrip(id: String) {
        val vehicleId = selectedId ?: return
        val store = selectedStore ?: return
        tripJob?.cancel()
        val revision = selectionRevision
        val request = ++tripRevision
        mutable.update { it?.copy(selectedTrip = null, tripLoading = true,
            operations = it.operations + AppOperation.TRIP_LOAD) }
        tripJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val trip = runInterruptible(Dispatchers.IO) { store.details(id) }
                publish(vehicleId, revision, tripRequest = request) { it.copy(selectedTrip = trip) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                publish(vehicleId, revision, tripRequest = request) { it.copy(
                    message = "No se pudo abrir este viaje. El resto del histórico sigue disponible.", messageRevision = it.messageRevision + 1) }
            } finally {
                publish(vehicleId, revision, tripRequest = request) { it.copy(tripLoading = false,
                    operations = it.operations - AppOperation.TRIP_LOAD) }
            }
        }
    }

    @Synchronized fun closeTrip() {
        tripRevision++
        tripJob?.cancel()
        mutable.update { it?.copy(selectedTrip = null, tripLoading = false,
            operations = it.operations - AppOperation.TRIP_LOAD) }
    }

    @Synchronized fun loadMap() {
        val vehicleId = selectedId ?: return
        val store = selectedStore ?: return
        if (mapJob?.isActive == true) return
        val revision = selectionRevision
        val request = ++mapRevision
        mutable.update { it?.copy(routeHistoryLoading = true, routeHistoryError = null) }
        mapJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val routes = runInterruptible(Dispatchers.IO) { store.routes(vehicleId) }
                publish(vehicleId, revision, mapRequest = request) { it.copy(routeHistory = routes) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                publish(vehicleId, revision, mapRequest = request) { it.copy(
                    routeHistoryError = "No se pudieron cargar los recorridos de este vehículo. Puedes volver a intentarlo.") }
            } finally {
                publish(vehicleId, revision, mapRequest = request) { it.copy(routeHistoryLoading = false) }
            }
        }
    }

    private fun invalidate() {
        selectionRevision++
        tripRevision++
        mapRevision++
        selectionJob?.cancel()
        tripJob?.cancel()
        mapJob?.cancel()
        selectedStore = null
    }

    private fun current(id: String, revision: Long) = selectedId == id && selectionRevision == revision

    @Synchronized private fun publish(id: String, revision: Long, tripRequest: Long? = null, mapRequest: Long? = null,
        update: (AppState) -> AppState) {
        if (!current(id, revision) || (tripRequest != null && tripRequest != tripRevision) ||
            (mapRequest != null && mapRequest != mapRevision)) return
        mutable.update { it?.let(update) }
    }

    private fun withConnection(snapshot: AppState, id: String): AppState =
        com.ingenierosweb.jumper.application.GarageViewState.combine(
            snapshot.copy(activeVehicle = repository.vehicles.get(id) ?: snapshot.activeVehicle), repository.state.value)
}
