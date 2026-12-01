package com.ingenierosweb.jumper.infrastructure

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.ingenierosweb.jumper.domain.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Private configuration is encrypted as a whole; no key or configuration enters diagnostics. */
class VictronConfigurationStore(private val context: Context, private val vehicleId: String) {
    private val file: AtomicFile
    private var configuration: JSONObject

    init {
        require(vehicleId.matches(Regex("[A-Za-z0-9-]+")))
        file = AtomicFile(File(context.noBackupFilesDir, "victron-$vehicleId.bin"))
        configuration = if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
            val bytes = file.openRead().use { it.readBytes() }
            require(bytes.size >= 29) { "Configuración Victron dañada" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.updateAAD(vehicleId.toByteArray(Charsets.UTF_8))
            JSONObject(cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8))
        } else JSONObject().put("enabled", false).put("devices", JSONArray())
        registerConfigurationSecrets(configuration)
        publishSafeConfiguration()
    }

    @Synchronized fun devices(): List<VictronDevice> {
        val rows = configuration.getJSONArray("devices")
        return (0 until rows.length()).map { rows.getJSONObject(it) }.map {
            VictronDevice(it.getString("address"), it.getString("name"), VictronDeviceKind.valueOf(it.getString("kind")))
        }
    }
    @Synchronized fun enabled(): Boolean = configuration.optBoolean("enabled")
    @Synchronized fun readKey(address: String): ByteArray? {
        val rows = configuration.getJSONArray("devices")
        val value = (0 until rows.length()).map { rows.getJSONObject(it) }
            .firstOrNull { it.getString("address") == normalizeBluetoothAddress(address) }?.optString("key")
            ?.takeIf { it.isNotBlank() } ?: return null
        DiagnosticRedaction.registerSecret(value)
        return value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
    @Synchronized fun setEnabled(value: Boolean) { update(JSONObject(configuration.toString()).put("enabled", value)) }
    @Synchronized fun saveDevice(address: String, name: String, kind: VictronDeviceKind, keyHex: String) {
        val normalized = normalizeBluetoothAddress(address)
        require(normalized.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}"))) { "Indica la dirección MAC de VictronConnect" }
        require(name.trim().isNotEmpty() && name.length <= 80) { "Indica un nombre de hasta 80 caracteres" }
        val key = keyHex.trim()
        DiagnosticRedaction.registerSecret(key)
        require(key.isEmpty() || key.matches(Regex("[0-9A-Fa-f]{32}"))) { "La clave opcional de Instant Readout debe tener 32 dígitos hexadecimales" }
        val rows = JSONArray()
        val current = configuration.getJSONArray("devices")
        val previous = (0 until current.length()).map { current.getJSONObject(it) }
            .firstOrNull { it.getString("address") == normalized }
        for (i in 0 until current.length()) if (current.getJSONObject(i).getString("address") != normalized) rows.put(current.getJSONObject(i))
        require(rows.length() < 8) { "Máximo 8 equipos por vehículo" }
        val device = JSONObject().put("address", normalized).put("name", name.trim()).put("kind", kind.name)
        // Editing a name must not disable advertising reception or expose the stored key in the form.
        val savedKey = key.ifEmpty { previous?.optString("key").orEmpty() }
        DiagnosticRedaction.registerSecret(savedKey)
        if (savedKey.isNotBlank()) device.put("key", savedKey.lowercase())
        rows.put(device)
        update(JSONObject(configuration.toString()).put("devices", rows))
    }
    @Synchronized fun removeDevice(address: String) {
        val rows = JSONArray()
        val current = configuration.getJSONArray("devices")
        for (i in 0 until current.length()) if (current.getJSONObject(i).getString("address") != normalizeBluetoothAddress(address)) rows.put(current.getJSONObject(i))
        update(JSONObject(configuration.toString()).put("devices", rows))
    }
    private fun update(next: JSONObject) {
        registerConfigurationSecrets(next)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        cipher.updateAAD(vehicleId.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(next.toString().toByteArray(Charsets.UTF_8))
        val output = file.startWrite()
        try { output.write(cipher.iv); output.write(encrypted); file.finishWrite(output) }
        catch (error: Throwable) { file.failWrite(output); throw error }
        configuration = next
        publishSafeConfiguration()
    }

    private fun registerConfigurationSecrets(value: JSONObject) {
        val rows = value.optJSONArray("devices") ?: return
        for (index in 0 until rows.length()) {
            DiagnosticRedaction.registerSecret(rows.getJSONObject(index).optString("key"))
        }
    }

    private fun publishSafeConfiguration() {
        runCatching {
            DiagnosticJournal.snapshot(File(context.filesDir, "diagnostics/victron/configuration.json"),
                safeVictronConfiguration(vehicleId, configuration))
        }.onFailure { error ->
            AppDebugLog.record(context, "victron_failure", "No se pudo conservar la configuración pública de diagnóstico", error,
                JSONObject().put("component", "VictronConfigurationStore").put("vehicle_id", vehicleId).put("operation", "publish_safe_configuration"))
        }
    }
    private fun encryptionKey(): SecretKey = synchronized(KEY_LOCK) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }
    companion object {
        private const val KEY_ALIAS = "jumper-victron-configuration-v1"
        private val KEY_LOCK = Any()
    }
}

/** Explicit field projection: encrypted storage, advertising keys and PINs never enter diagnostics. */
internal fun safeVictronConfiguration(vehicleId: String, configuration: JSONObject): JSONObject {
    val devices = JSONArray()
    val source = configuration.optJSONArray("devices") ?: JSONArray()
    for (index in 0 until source.length()) {
        val device = source.getJSONObject(index)
        devices.put(JSONObject().put("id", device.getString("address")).put("name", device.getString("name"))
            .put("type", device.getString("kind")).put("enabled", configuration.optBoolean("enabled"))
            .put("key_present", device.optString("key").isNotBlank()))
    }
    return JSONObject().put("schema_version", 1).put("vehicle_id", vehicleId)
        .put("enabled", configuration.optBoolean("enabled")).put("devices", devices)
}
