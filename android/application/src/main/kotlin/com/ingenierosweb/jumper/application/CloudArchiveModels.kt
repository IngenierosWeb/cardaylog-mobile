package com.ingenierosweb.jumper.application

import java.net.URI

data class CloudArchiveState(
    val endpoint: String = "",
    val enabled: Boolean = false,
    val tokenPresent: Boolean = false,
    val running: Boolean = false,
    val filesPending: Int = 0,
    val filesCompleted: Int = 0,
    val bytesSent: Long = 0,
    val lastSuccessMs: Long? = null,
    val detail: String = "Archivo privado desactivado",
    val victronDevices: List<VictronArchiveDeviceProgress> = emptyList(),
    val knownProgress: ArchiveFileProgress? = null,
    val inventoryCheckedMs: Long? = null,
    val inventoryScanComplete: Boolean = false,
    val linkedEmail: String = "",
)

object CloudArchivePolicy {
    const val MAX_CHUNK = 256 * 1024

    fun endpoint(input: String): String {
        val uri = URI(input.trim())
        require(input.length <= 2048 && uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65535) &&
            uri.path.split('/').none { it == "." || it == ".." } && !uri.path.contains('\\')) {
            "Indica una URL HTTPS sin usuario, contraseña, parámetros ni fragmentos"
        }
        return uri.toASCIIString().trimEnd('/')
    }

    fun acceptsAck(offset: Long, length: Int, nextOffset: Long): Boolean =
        offset >= 0 && length in 0..MAX_CHUNK && offset <= Long.MAX_VALUE - length && nextOffset == offset + length

    fun canContinue(offset: Long, fingerprint: String, length: Long, currentFingerprint: String): Boolean =
        offset >= 0 && length >= offset && fingerprint == currentFingerprint

    fun credentialForDestination(previousEndpoint: String, previousToken: String, endpoint: String, inputToken: String): String {
        if (inputToken.isNotBlank()) return inputToken.trim()
        require(previousEndpoint == endpoint || previousToken.isBlank()) { "Introduce la credencial para el nuevo destino" }
        return previousToken
    }
}

/** Confirmations apply to the current local version at checkedEpochMs, for this destination only. */
data class ArchiveFileProgress(
    val totalFiles: Int = 0,
    val confirmedFiles: Int = 0,
    val totalBytes: Long = 0,
    val confirmedBytes: Long = 0,
) {
    val complete: Boolean get() = totalFiles > 0 && confirmedFiles == totalFiles
}

data class VictronArchiveDeviceProgress(
    val vehicleId: String,
    val address: String,
    val history: ArchiveFileProgress,
    val live: ArchiveFileProgress,
    val shared: ArchiveFileProgress,
    val checkedEpochMs: Long,
)
