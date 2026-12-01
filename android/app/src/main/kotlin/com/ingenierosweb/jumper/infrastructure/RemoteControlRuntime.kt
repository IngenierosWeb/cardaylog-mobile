package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import com.ingenierosweb.jumper.application.*
import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Own HTTP lane and encrypted journal. This runtime never owns or calls a Bluetooth transport. */
class RemoteControlRuntime internal constructor(private val context: Context, private val repository: AppRepository,
    private val request: (CloudArchiveSettings, String, JSONObject) -> JSONObject = RemoteControlHttp()::post) {
    val gateway = RemoteQueryGateway()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settingsStore = CloudArchiveSettingsStore(context)
    private val preferences = context.getSharedPreferences("remote-control-local", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(RemoteControlState(enabled = preferences.getBoolean("enabled", false)))
    val state = mutable.asStateFlow()
    private val cancelled = AtomicBoolean(false)
    @Volatile private var serviceActive = false
    private var loop: Job? = null
    private var journal = JSONObject()
    private var recovering = true
    private var initialized = false
    private var lastEvent: String? = null

    private fun record(phase: String, command: JSONObject? = journal.optJSONObject("pending")?.optJSONObject("command"),
        httpStatus: Int? = null, code: String? = null) {
        val id = command?.optString("command_id")?.takeIf { it.matches(Regex("[0-9a-f-]{36}")) }
        val action = command?.optString("action")?.takeIf { it.matches(Regex("[a-z_.]{1,80}")) }
        val key = "$phase:$id:$action:$httpStatus:$code"
        if (lastEvent == key) return
        lastEvent = key
        runCatching { repository.store.event("remote_control", JSONObject().put("phase", phase)
            .put("command_id", id).put("action", action).put("http_status", httpStatus).put("code", code).toString()) }
    }

    fun enabled(value: Boolean) {
        preferences.edit().putBoolean("enabled", value).apply()
        mutable.update { it.copy(enabled = value, detail = if (value) "Esperando permiso del servidor" else "Control remoto desactivado") }
        if (value && state.value.active == null) cancelled.set(false)
        if (!value) cancelPending()
    }
    fun cancelPending() { cancelled.set(true); gateway.cancelAll() }
    fun serviceActive(value: Boolean) { serviceActive = value; if (!value) gateway.pump(null, emptyMap(), SystemClock.elapsedRealtime()) }
    fun start() {
        if (loop != null) return
        loop = scope.launch {
            while (isActive) {
                try {
                    initialize()
                    if (journal.has("pending") || journal.has("claim") ||
                        (state.value.enabled && (serviceActive || repository.state.value.interfaceVisible))) step()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    record("channel_error", httpStatus = (error as? RemoteControlHttpFailure)?.status, code = error.javaClass.simpleName)
                    mutable.update { it.copy(active = journal.optJSONObject("pending")?.optJSONObject("command")?.optString("action"), detail = when ((error as? RemoteControlHttpFailure)?.status) {
                        401, 403 -> "Sin permiso de control en el servidor"
                        404 -> "Servidor sin canal de control disponible"
                        else -> "Control pendiente; se reintentará al recuperar conexión"
                    }) }
                    delay(10_000)
                }
                delay(5000)
            }
        }
    }

    /** The encrypted inbox survives suspension; stopping never cancels the BLE actor. */
    suspend fun stop() {
        loop?.cancel()
        gateway.cancelAll()
        loop?.join()
        loop = null
    }

    private fun initialize() {
        if (initialized) return
        journal = settingsStore.readControl() ?: JSONObject()
        recovering = journal.has("pending")
        val history = journal.optJSONArray("history") ?: JSONArray()
        mutable.update { it.copy(history = (0 until history.length()).map { history.getString(it) }.asReversed()) }
        initialized = true
    }

    internal suspend fun runOnce() { initialize(); step() }

    private fun save() = settingsStore.saveControl(journal)
    private fun lease(pending: JSONObject) = JSONObject().put("fence", pending.getLong("fence"))
        .put("lease_token", pending.getString("lease_token"))
    private fun jsonResult(status: String, data: JSONObject, artifacts: String = "none") =
        JSONObject().put("status", status).put("data", data).put("artifacts_status", artifacts)
    private fun error(status: String, code: String) = jsonResult(status, JSONObject().put("code", code))
    private fun token(vin: String?): RemoteSessionToken? = repository.remoteSessionToken()?.takeIf { vin == null || it.vin == vin }
    private fun targetVin(command: JSONObject) = command.getJSONObject("target").optString("vin").takeIf { it.isNotBlank() && it != "null" }
    private fun capabilities(vin: String?) = JSONArray().apply {
        listOf("app.status", "archive.sync_now").plus(if (vin != null && serviceActive)
            listOf("vehicle.read_parameters", "vehicle.read_engine_faults", "app.refresh_documents") else emptyList())
            .forEach { put(JSONObject().put("action", it).put("action_version", 1)) }
    }

    private suspend fun step() {
        val settings = settingsStore.load()
        if (settings.endpoint.isBlank() || settings.token.isBlank()) return
        val binding = cloudHash((settings.endpoint + "\u0000" + settings.token).toByteArray())
        if (journal.has("binding") && journal.getString("binding") != binding) {
            mutable.update { it.copy(detail = "Destino cambiado; diario anterior conservado y control bloqueado") }
            return
        }
        journal.put("binding", binding)
        var pending = journal.optJSONObject("pending")
        if (pending == null) {
            if (!state.value.enabled) return
            if ((journal.optJSONArray("completed")?.length() ?: 0) >= 10_000 || (journal.optJSONArray("unreconciled")?.length() ?: 0) >= 100) {
                mutable.update { it.copy(detail = "Diario de control completo; resultados conservados") }
                return
            }
            val vin = repository.remoteSessionToken()?.vin
            val claim = journal.optJSONObject("claim") ?: JSONObject().put("claim_id", UUID.randomUUID().toString())
                .put("lease_token", Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING))
                .put("vin", vin ?: JSONObject.NULL).put("capabilities", capabilities(vin)).also { journal.put("claim", it); save() }
            val claimStartedMs = SystemClock.elapsedRealtime()
            val response = try { request(settings, "/v1/control/claim", claim) }
            catch (failure: RemoteControlHttpFailure) {
                if (failure.status == 409) { journal.remove("claim"); save() }
                throw failure
            }
            val command = response.optJSONObject("command")
            if (command == null) {
                journal.remove("claim"); save(); recovering = false
                record("ready")
                mutable.update { it.copy(detail = "Disponible; esperando órdenes autorizadas") }
                return
            }
            require(UUID.fromString(command.getString("command_id")).toString() == command.getString("command_id"))
            require(command.getInt("schema_version") == 1 && command.getInt("action_version") == 1)
            require(command.getJSONObject("target").getString("device_id") == settingsStore.producerId())
            val serverNow = response.getLong("server_time_ms")
            pending = JSONObject().put("command", command).put("fence", response.getLong("fence"))
                .put("lease_token", claim.getString("lease_token")).put("phase", "admitted")
                .put("expires_elapsed_ms", RemoteDeadline.fromServer(claimStartedMs, serverNow, command.getLong("expires_ms"), 300_000))
                .put("deadline_elapsed_ms", RemoteDeadline.fromServer(claimStartedMs, serverNow,
                    minOf(command.getLong("expires_ms"), response.getLong("lease_until_ms")), 30_000))
            journal.put("pending", pending); journal.remove("claim"); save()
            record("admitted", command, 200)
        }
        val command = pending.getJSONObject("command")
        val id = command.getString("command_id")
        val action = command.getString("action")
        mutable.update { it.copy(active = action, detail = "Orden recibida: $action") }
        if (!pending.has("result")) {
            val previouslySeen = journal.optJSONArray("completed")?.let { list -> (0 until list.length()).any { list.getString(it) == id } } == true
            val session = token(targetVin(command))
            val rejected = when {
                previouslySeen -> "DUPLICATE_LOCAL_COMMAND"
                !state.value.enabled || cancelled.get() -> "LOCAL_CANCEL"
                targetVin(command) != null && session == null -> "IDENTITY_UNVERIFIED"
                SystemClock.elapsedRealtime() >= pending.getLong("deadline_elapsed_ms") -> "LEASE_EXPIRED"
                else -> null
            }
            if (rejected != null && pending.optString("phase") == "admitted") {
                pending.put("result", error(if (rejected == "LOCAL_CANCEL") "cancelled" else "rejected", rejected)); save()
            } else {
                val replay = recovering || pending.optString("phase") != "admitted"
                if (pending.optString("phase") == "admitted") record("start_requested", command)
                pending.put("phase", "start_requested"); save()
                try {
                    val ack = request(settings, "/v1/control/commands/$id/start", lease(pending))
                    require(ack.getString("command_id") == id && ack.getLong("fence") == pending.getLong("fence") && ack.getString("state") == "started")
                    if (ack.optBoolean("cancel_requested")) cancelled.set(true)
                } catch (failure: RemoteControlHttpFailure) {
                    if (failure.status != 409) throw failure
                    pending.put("result", error("failed", "OUTCOME_UNKNOWN_AFTER_START")); save()
                }
                if (!pending.has("result")) {
                    pending.put("phase", "started"); save()
                    record("started", command, 200)
                    val result = if (replay) error("failed", "CLIENT_RESTART_NO_REEXECUTION")
                    else if (cancelled.get() || !state.value.enabled) error("cancelled", "CANCEL_REQUESTED")
                    else executeWithHeartbeat(settings, pending, session)
                    val bounded = if (result.getJSONObject("data").toString().toByteArray().size > 16 * 1024)
                        error("failed", "RESULT_TOO_LARGE") else result
                    pending.put("result", bounded); save()
                }
            }
        }
        val result = pending.getJSONObject("result")
        val payload = JSONObject(result.toString()).put("fence", pending.getLong("fence")).put("lease_token", pending.getString("lease_token"))
        var delivery = "confirmed"
        try {
            val ack = request(settings, "/v1/control/commands/$id/result", payload)
            require(ack.opt("result_received") == true && ack.getString("command_id") == id && ack.getLong("fence") == pending.getLong("fence"))
        } catch (failure: RemoteControlHttpFailure) {
            if (failure.status !in listOf(404, 409)) throw failure
            // A fenced/terminal server attempt cannot accept this result. Keep its complete encrypted evidence.
            val unresolved = journal.optJSONArray("unreconciled") ?: JSONArray()
            if (unresolved.length() >= 100) throw failure
            unresolved.put(JSONObject(pending.toString()).put("delivery_http_status", failure.status))
            journal.put("unreconciled", unresolved)
            delivery = "sin confirmar; conservado en el móvil"
            record("result_unreconciled", command, failure.status, result.getString("status"))
            save()
        }
        val history = journal.optJSONArray("history") ?: JSONArray()
        history.put("$action · ${result.getString("status")} · $delivery")
        val completed = journal.optJSONArray("completed") ?: JSONArray()
        completed.put(id)
        journal.put("history", JSONArray((maxOf(0, history.length()-100) until history.length()).map { history.getString(it) }))
        journal.put("completed", JSONArray((0 until completed.length()).map { completed.getString(it) }.distinct()))
        journal.remove("pending"); save(); recovering = false; cancelled.set(false)
        if (delivery == "confirmed") record("result_confirmed", command, 200, result.getString("status"))
        mutable.update { it.copy(active = null, detail = "Última orden: ${result.getString("status")} · $delivery",
            history = (0 until journal.getJSONArray("history").length()).map { journal.getJSONArray("history").getString(it) }.asReversed()) }
    }

    private suspend fun executeWithHeartbeat(settings: CloudArchiveSettings, pending: JSONObject, session: RemoteSessionToken?): JSONObject = coroutineScope {
        val id = pending.getJSONObject("command").getString("command_id")
        val pulse = launch(Dispatchers.IO) {
            while (isActive) {
                delay(5000)
                try {
                    val response = request(settings, "/v1/control/commands/$id/heartbeat", lease(pending))
                    require(response.getString("command_id") == id && response.getLong("fence") == pending.getLong("fence") && response.getString("state") == "started")
                    if (response.optBoolean("cancel_requested")) { cancelled.set(true); gateway.cancelAll() }
                } catch (_: Exception) { cancelled.set(true); gateway.cancelAll(); break }
            }
        }
        try { execute(pending.getJSONObject("command"), session, pending.getLong("expires_elapsed_ms")) }
        catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            if (cancelled.get() || !state.value.enabled) error("cancelled", "CANCEL_REQUESTED") else error("failed", "EXECUTION_FAILED")
        } finally { pulse.cancelAndJoin() }
    }

    private suspend fun execute(command: JSONObject, session: RemoteSessionToken?, expiresMs: Long): JSONObject {
        val action = command.getString("action")
        fun checkIdentity() { check(SystemClock.elapsedRealtime() < expiresMs && !cancelled.get() && state.value.enabled && (targetVin(command) == null || session != null && token(targetVin(command)) == session)) }
        checkIdentity()
        val result = when (action) {
            "app.status" -> repository.state.value.let { current -> jsonResult("succeeded", JSONObject()
                .put("identity_confirmed", current.identityConfirmed).put("vin", repository.remoteSessionToken()?.vin ?: JSONObject.NULL)
                .put("bluetooth", current.vehicleSessionActive).put("recording", current.recording).put("samples", current.samples)
                .put("app_version", com.ingenierosweb.jumper.BuildConfig.VERSION_NAME)
                .put("app_version_code", com.ingenierosweb.jumper.BuildConfig.VERSION_CODE)
                .put("observed_at", Instant.now().toString())) }
            "archive.sync_now" -> { CloudArchiveRuntime.get(context).sendNow(); jsonResult("succeeded", JSONObject().put("sync_requested", true).put("delivery_confirmed", false), "pending_upload") }
            "app.refresh_documents" -> {
                val vehicle = requireNotNull(repository.activeVehicle)
                val client = VehicleArchiveClient(context, VehicleDocumentStore(context))
                val index = client.list(vehicle) { checkIdentity() }
                checkIdentity()
                jsonResult("succeeded", JSONObject().put("documents", index.documents.size).put("index_refreshed", true))
            }
            "vehicle.read_parameters" -> {
                val args = command.getJSONObject("arguments")
                val list = args.getJSONArray("parameters"); val parameters = (0 until list.length()).map { list.getString(it) }
                val now = SystemClock.elapsedRealtime()
                val response = withTimeoutOrNull(20_000) { gateway.submit(requireNotNull(session), parameters, args.getLong("max_age_ms"), now, minOf(now + 18_000, expiresMs)).await() }
                    ?: RemoteParameterOutcome("failed", emptyMap(), error = "TRIP_ACTOR_UNAVAILABLE")
                checkIdentity()
                if (response.error != null) error(response.status, requireNotNull(response.error))
                else jsonResult(response.status, JSONObject().put("readings", JSONArray(parameters.map { parameter ->
                    val reading = response.values[parameter]
                    JSONObject().put("parameter", parameter).put("value", reading?.value ?: JSONObject.NULL)
                        .put("unit", RemoteParameters.catalog.getValue(parameter).unit)
                        .put("observed_at", reading?.let { Instant.ofEpochMilli(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it.elapsedMs)).toString() } ?: JSONObject.NULL)
                        .put("ecu", JSONObject.NULL).put("status", if (reading == null) response.missingStatus else "OK")
                })))
            }
            "vehicle.read_engine_faults" -> cachedFaults(command)
            else -> error("rejected", "UNSUPPORTED_ACTION")
        }
        checkIdentity()
        return result
    }

    private fun cachedFaults(command: JSONObject): JSONObject {
        val args = command.getJSONObject("arguments")
        if (args.getString("freshness") != "cached") return error("rejected", "FRESH_SCAN_NOT_IMPLEMENTED_SAFELY")
        val report = repository.state.value.faultReport ?: return error("failed", "NO_CACHED_REPORT")
        val age = System.currentTimeMillis() - Instant.parse(report.utc).toEpochMilli()
        if (age !in 0..args.getLong("max_age_ms")) return error("failed", "CACHED_REPORT_TOO_OLD")
        val categories = JSONObject()
        for ((name, kind) in listOf("stored" to FaultKind.STORED, "pending" to FaultKind.PENDING, "permanent" to FaultKind.PERMANENT)) {
            val groups = report.categories.filter { it.kind == kind }
            val ok = groups.isNotEmpty() && groups.all { it.status == FaultStatus.OK }
            val codes = groups.flatMap { it.codes }.map { it.code }.distinct()
            if (ok && (codes.size > 128 || codes.any { !it.matches(Regex("[PBCU][0-3][0-9A-F]{3}")) }))
                return error("failed", "CACHED_REPORT_NOT_REPRESENTABLE")
            val status = if (ok) "OK" else if (groups.any { it.status == FaultStatus.UNSUPPORTED }) "UNSUPPORTED" else "NO_DATA"
            categories.put(name, JSONObject().put("status", status).put("codes", if (ok) JSONArray(codes) else JSONObject.NULL))
        }
        return jsonResult("partial", JSONObject().put("observed_at", report.utc).put("execution_mode", "cached")
            .put("mil", report.milOn ?: JSONObject.NULL).put("categories", categories))
    }
}
