package com.ingenierosweb.jumper.infrastructure

import android.util.Base64
import com.ingenierosweb.jumper.application.AccountLinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom

internal class AccountLinkHttpError(val status: Int) : IOException()

/** Only the human confirmation code leaves the phone for the web browser. */
internal class ArchiveAccountLink(
    private val store: CloudArchiveSettingsStore,
    private val producer: suspend () -> String,
    private val install: suspend (JSONObject, String) -> Unit,
    private val request: (String, String, JSONObject) -> JSONObject = CloudArchiveHttp()::link,
) {
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(AccountLinkState())
    val state = mutable.asStateFlow()

    suspend fun start(): String? {
        update {
            val settings = store.load()
            check(settings.endpoint.isBlank() || settings.endpoint == CloudArchiveActivation.ENDPOINT) {
                "La vinculación con Google está disponible para el servidor de CarDayLog. Se conserva tu servidor actual."
            }
            val previous = pending()
            if (previous != null) { present(previous); return@update }
            val id = producer()
            val secret = Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) },
                Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
            val reply = request("start", settings.token, JSONObject().put("producerId", id)
                .put("credentialSha256", cloudHash(secret.toByteArray())))
            val code = reply.getString("userCode").replace("-", "")
            require(code.matches(Regex("[A-HJ-NP-Z2-9]{8}")))
            val deviceCode = reply.getString("deviceCode")
            require(deviceCode.matches(Regex("[A-Za-z0-9_-]{32,128}")))
            require(reply.getLong("expiresIn") in 1..900)
            val attempt = JSONObject().put("code", code).put("deviceCode", deviceCode)
                .put("producerId", id).put("token", secret).put("previousEndpoint", settings.endpoint)
                .put("previousHash", cloudHash(settings.token.toByteArray())).put("hasPrior", settings.token.isNotEmpty())
                .put("interval", reply.getInt("interval").coerceIn(5, 60))
            store.saveAccountLink(attempt)
            present(attempt)
        }
        return state.value.code.takeIf { it.isNotEmpty() && state.value.reviewEmail.isEmpty() && state.value.message.isEmpty() }
    }

    suspend fun monitor() {
        update {
            val attempt = pending()
            if (attempt != null && attempt.has("email") && attempt.getBoolean("hasPrior")) finish(attempt)
            else present(attempt)
        }
        while (true) {
            val active = state.first { it.code.isNotEmpty() && it.reviewEmail.isEmpty() && !it.busy }
            delay(active.intervalSeconds * 1000L)
            update {
                val attempt = pending() ?: return@update
                if (attempt.getString("code") != active.code) return@update
                if (attempt.has("email")) { present(attempt); return@update }
                val reply = poll(attempt)
                when (reply.getString("status")) {
                    "pending" -> present(attempt)
                    "linked" -> {
                        val email = checkedEmail(attempt, reply)
                        attempt.put("email", email)
                        store.saveAccountLink(attempt)
                        if (attempt.getBoolean("hasPrior")) finish(attempt) else present(attempt)
                    }
                    else -> throw IOException()
                }
            }
        }
    }

    suspend fun confirm() = update {
        pending()?.takeIf { it.has("email") }?.let { attempt ->
            val reply = poll(attempt)
            if (reply.getString("status") != "linked" || checkedEmail(attempt, reply) != attempt.getString("email"))
                throw AccountLinkHttpError(409)
            finish(attempt)
        }
    }

    private fun poll(attempt: JSONObject) = request("poll", attempt.getString("token"),
        JSONObject().put("deviceCode", attempt.getString("deviceCode")))

    private fun checkedEmail(attempt: JSONObject, reply: JSONObject): String {
        require(reply.getString("producerId") == attempt.getString("producerId"))
        val email = reply.getString("email")
        require(email.length in 3..254 && '@' in email && email.none { it.isWhitespace() || it.isISOControl() })
        return email
    }

    suspend fun cancel() {
        var revoked: JSONObject? = null
        update {
            revoked = pending()
            store.clearAccountLink()
            present(null)
        }
        revoked?.let { attempt -> withContext(Dispatchers.IO) {
            try { request("cancel", attempt.getString("token"), JSONObject().put("deviceCode", attempt.getString("deviceCode"))) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* The phone discarded its uninstalled credential. */ }
        } }
    }

    private suspend fun finish(attempt: JSONObject) {
        install(attempt, attempt.getString("email"))
        store.clearAccountLink()
        present(null)
    }

    private fun pending(): JSONObject? {
        val attempt = store.readAccountLink() ?: return null
        val settings = store.load()
        if (settings.token == attempt.getString("token") && settings.accountEmail.isNotEmpty()) {
            store.clearAccountLink()
            present(null)
            return null
        }
        // The server can recover an already-approved pairing even when the human code
        // expires while the phone is offline. Only its response can discard that attempt.
        if (attempt.getString("previousEndpoint") != settings.endpoint ||
            attempt.getString("previousHash") != cloudHash(settings.token.toByteArray())) throw AccountLinkHttpError(409)
        return attempt
    }

    private fun present(attempt: JSONObject?) {
        mutable.value = AccountLinkState(code = attempt?.getString("code").orEmpty(),
            reviewEmail = attempt?.optString("email").orEmpty(), intervalSeconds = attempt?.optInt("interval", 5) ?: 5)
    }

    private suspend fun update(action: suspend () -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            mutable.value = mutable.value.copy(busy = true)
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: AccountLinkHttpError) {
                val terminal = e.status in setOf(401, 403, 409, 410)
                if (terminal) { store.clearAccountLink(); present(null) }
                mutable.value = mutable.value.copy(message = when (e.status) {
                    401, 403 -> "El archivo ha rechazado la solicitud de este móvil. Revisa el acceso a tu archivo antes de volver a intentarlo."
                    409 -> "La cuenta, el dispositivo o el destino no coinciden. Tu archivo anterior se conserva."
                    410 -> "El código ha caducado o se ha cancelado. Solicita uno nuevo."
                    429 -> "Espera unos segundos antes de volver a intentarlo."
                    else -> "El servidor de vinculación no está disponible. Inténtalo más tarde."
                }, intervalSeconds = if (e.status == 429) 30 else mutable.value.intervalSeconds)
            } catch (_: Exception) {
                runCatching { store.readAccountLink() }.getOrNull()?.takeIf { it.has("email") }?.let(::present)
                mutable.value = mutable.value.copy(message = "No se pudo completar la vinculación. Revisa la conexión y vuelve a intentarlo.")
            } finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }

    companion object {
        fun browserUrl(code: String): String {
            require(code.matches(Regex("[A-HJ-NP-Z2-9]{8}")))
            return "https://cardaylog-web.vercel.app/vincular.html#code=" + code.chunked(4).joinToString("-")
        }
    }
}
