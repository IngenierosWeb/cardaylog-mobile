package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class CloudArchiveSettings(val endpoint: String = "", val token: String = "", val enabled: Boolean = false,
    val accountEmail: String = "", val previousTokenFingerprint: String = "")

/** Credentials and queue live outside diagnostics, public storage and Android backup. */
internal class CloudArchiveSettingsStore(context: Context) {
    val directory = File(context.noBackupFilesDir, "cloud-archive").apply { mkdirs() }
    private val configuration = File(directory, "configuration.json")
    private val producer = File(directory, "producer.json")

    fun hasConfiguration(): Boolean = configuration.exists() || File(configuration.path + ".bak").exists()

    fun readActivation(): JSONObject? = File(directory, "activation.json").takeIf {
        it.exists() || File(it.path + ".bak").exists()
    }?.let(::decrypt)

    fun saveActivation(value: JSONObject) = encrypt(File(directory, "activation.json"), value)

    private val accountLink = File(directory, "account-link.json")
    fun readAccountLink(): JSONObject? =
        if (accountLink.exists() || File(accountLink.path + ".bak").exists()) decrypt(accountLink) else null
    fun saveAccountLink(value: JSONObject) = encrypt(accountLink, value)
    fun clearAccountLink() = android.util.AtomicFile(accountLink).delete()

    @Synchronized fun readControl(): JSONObject? = File(directory, "control-journal.json").takeIf {
        it.exists() || File(it.path + ".bak").exists()
    }?.let(::decrypt)

    @Synchronized fun saveControl(value: JSONObject) = encrypt(File(directory, "control-journal.json"), value)

    fun clearActivation() {
        File(directory, "activation.json").delete()
        File(directory, "activation.json.bak").delete()
    }

    fun producerId(): String {
        if (producer.exists() || File(producer.path + ".bak").exists()) {
            return UUID.fromString(cloudRead(producer).getString("id")).toString()
        }
        return UUID.randomUUID().toString().also { cloudWrite(producer, JSONObject().put("id", it)) }
    }

    fun load(): CloudArchiveSettings {
        if (!configuration.exists() && !File(configuration.path + ".bak").exists()) return CloudArchiveSettings()
        val json = decrypt(configuration)
        return CloudArchiveSettings(json.getString("endpoint"), json.getString("token"), json.getBoolean("enabled"),
            json.optString("accountEmail"), json.optString("previousTokenFingerprint"))
    }

    private fun decrypt(file: File): JSONObject {
        val encrypted = cloudReadCommitted(file)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(encrypted.getString("iv"), Base64.NO_WRAP)))
        val json = JSONObject(String(cipher.doFinal(Base64.decode(encrypted.getString("data"), Base64.NO_WRAP)), Charsets.UTF_8))
        return json
    }

    fun save(value: CloudArchiveSettings) {
        encrypt(configuration, JSONObject().put("endpoint", value.endpoint).put("token", value.token).put("enabled", value.enabled)
            .put("accountEmail", value.accountEmail).put("previousTokenFingerprint", value.previousTokenFingerprint))
        clearActivation()
    }

    /** Caller holds the same runtime lock as configure() and the upload worker. */
    fun adoptLinkedAccount(attempt: JSONObject, email: String): CloudArchiveSettings {
        val before = load()
        val expected = attempt.getString("previousHash")
        if (before.endpoint != attempt.getString("previousEndpoint") ||
            cloudHash(before.token.toByteArray()) != expected || producerId() != attempt.getString("producerId"))
            throw AccountLinkHttpError(409)
        val linked = CloudArchiveSettings(CloudArchiveActivation.ENDPOINT, attempt.getString("token"),
            if (hasConfiguration()) before.enabled else true, email, if (before.token.isEmpty()) "" else expected)
        save(linked)
        return linked
    }

    private fun encrypt(file: File, value: JSONObject) {
        val clear = value.toString().toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cloudWrite(file, JSONObject().put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(cipher.doFinal(clear), Base64.NO_WRAP)))
        clear.fill(0)
    }

    fun queue(endpoint: String, credential: String): File {
        val queue = File(directory, "queue").apply { mkdirs() }
        val marker = File(queue, "destination.json")
        val fingerprint = cloudHash(credential.toByteArray())
        val previous = if (marker.exists() || File(marker.path + ".bak").exists()) cloudReadCommitted(marker) else JSONObject()
        if (previous.optString("endpoint") != endpoint || previous.optString("credential_fingerprint") != fingerprint) {
            // After a successful account link the signed-in owner and producer are unchanged.
            // The encrypted predecessor survives process death between configuration and marker writes.
            val stored = load()
            if (stored.previousTokenFingerprint.isNotEmpty() && stored.endpoint == endpoint && stored.token == credential &&
                previous.optString("endpoint") == endpoint && previous.optString("credential_fingerprint") == stored.previousTokenFingerprint) {
                cloudWrite(marker, JSONObject().put("endpoint", endpoint).put("credential_fingerprint", fingerprint))
                return queue
            }
            // This private directory contains queue copies only; originals are always under files/diagnostics.
            queue.listFiles().orEmpty().forEach { it.deleteRecursively() }
            cloudWrite(marker, JSONObject().put("endpoint", endpoint).put("credential_fingerprint", fingerprint))
        }
        return queue
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    companion object { private const val ALIAS = "jumper_cloud_archive_v1" }
}
