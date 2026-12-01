package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A private upgrade offer grants one producer upload-only access, never archive reading access. */
internal class CloudArchiveActivation(
    private val context: Context,
    private val store: CloudArchiveSettingsStore,
    private val bundle: () -> ByteArray? = { runCatching { context.assets.open("archive-activation.json").use { it.readBytes() } }.getOrNull() },
    private val now: () -> Long = System::currentTimeMillis,
    private val commit: (CloudArchiveSettings, () -> Unit) -> Unit = { value, check -> check(); store.save(value) },
    private val request: (String, String, String, String) -> JSONObject,
) {
    fun available(): Boolean = !store.hasConfiguration() && (store.readActivation() != null || offer() != null)

    fun activate(checkActive: () -> Unit): CloudArchiveSettings? {
        if (store.hasConfiguration()) return null
        val pending = store.readActivation() ?: offer()?.apply {
            put("producer_id", store.producerId())
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            put("token", Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING))
            bytes.fill(0)
            store.saveActivation(this)
        } ?: return null
        checkActive()
        val producer = pending.getString("producer_id")
        val token = pending.getString("token")
        val hash = cloudHash(token.toByteArray())
        val response = request(pending.getString("endpoint"), pending.getString("grant"), producer, hash)
        if (response.opt("activated") != true || response.optString("producer_id") != producer || response.optString("credential_sha256") != hash)
            throw CloudArchiveFailure("No se pudo confirmar el alta privada. Los datos siguen en el móvil.")
        return CloudArchiveSettings(pending.getString("endpoint"), token, true).also { commit(it, checkActive) }
    }

    private fun offer(): JSONObject? {
        val encrypted = bundle()?.let { runCatching { JSONObject(String(it, Charsets.UTF_8)) }.getOrNull() } ?: return null
        val registry = AtomicFile(File(context.filesDir, "vehicles.json"))
        val rows = runCatching { registry.openRead().bufferedReader().use { JSONObject(it.readText()).getJSONArray("vehicles") } }.getOrNull() ?: return null
        for (index in 0 until rows.length()) {
            val decoded = runCatching {
                val id = UUID.fromString(rows.getJSONObject(index).getString("id")).toString()
                val key = MessageDigest.getInstance("SHA-256").digest(("jumper-archive-activation-v1:" + id).toByteArray())
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, Base64.decode(encrypted.getString("iv"), Base64.NO_WRAP)))
                key.fill(0)
                cipher.updateAAD("com.ingenierosweb.jumper/archive-activation/v1".toByteArray())
                val clear = cipher.doFinal(Base64.decode(encrypted.getString("data"), Base64.NO_WRAP))
                val value = try { JSONObject(String(clear, Charsets.UTF_8)) } finally { clear.fill(0) }
                require(value.getString("endpoint") == ENDPOINT)
                require(value.getLong("expires_ms") > now())
                val grant = value.getString("grant")
                require(grant.length in 32..512 && grant.all { it.code in 33..126 })
                value
            }.getOrNull()
            if (decoded != null) return decoded
        }
        return null
    }

    companion object { const val ENDPOINT = "https://furgo.ingenierosweb.co" }
}
