package com.ingenierosweb.jumper.application

enum class ConnectionPhase {
    DISCONNECTED, WAITING_PERMISSION, PAIRING, DISCOVERING, SUBSCRIBING, CONNECTING,
    CONFIGURING, IDENTIFYING, VERIFYING, AWAITING_VEHICLE, WAITING_ENGINE,
    READING_FAULTS, READY, RECONNECTING, DISCONNECTING, WAITING_START, ERROR, ENGINE_REJECTED, WAITING_VIN, VIN_UNAVAILABLE
}

data class ConnectionStatus(
    val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val detail: String? = null,
    val attempt: Int = 0,
    val retryInSeconds: Int? = null,
    val sinceElapsedMs: Long = 0
) {
    val title: String get() = when (phase) {
        ConnectionPhase.DISCONNECTED -> "Sin conexión"
        ConnectionPhase.WAITING_PERMISSION -> "Permisos pendientes"
        ConnectionPhase.PAIRING -> "Vinculando adaptador"
        ConnectionPhase.DISCOVERING -> "Buscando adaptador"
        ConnectionPhase.SUBSCRIBING -> "Preparando conexión"
        ConnectionPhase.CONNECTING -> "Conectando"
        ConnectionPhase.CONFIGURING -> "Preparando ECU"
        ConnectionPhase.IDENTIFYING -> "Identificando"
        ConnectionPhase.VERIFYING -> "Comprobando ECU"
        ConnectionPhase.AWAITING_VEHICLE -> "Vehículo detectado"
        ConnectionPhase.WAITING_ENGINE -> "Esperando vehículo"
        ConnectionPhase.ENGINE_REJECTED -> "Datos pendientes"
        ConnectionPhase.WAITING_VIN -> "VIN pendiente"
        ConnectionPhase.VIN_UNAVAILABLE -> "VIN pendiente"
        ConnectionPhase.READING_FAULTS -> "Leyendo fallos"
        ConnectionPhase.READY -> "Conectado"
        ConnectionPhase.RECONNECTING -> "Reintentando"
        ConnectionPhase.DISCONNECTING -> "Desconectando"
        ConnectionPhase.WAITING_START -> if (retryInSeconds != null) "En espera" else "En pausa"
        ConnectionPhase.ERROR -> "Error de conexión"
    }
    val inProgress: Boolean get() = phase in setOf(
        ConnectionPhase.PAIRING, ConnectionPhase.DISCOVERING, ConnectionPhase.SUBSCRIBING,
        ConnectionPhase.CONNECTING, ConnectionPhase.CONFIGURING, ConnectionPhase.IDENTIFYING,
        ConnectionPhase.VERIFYING, ConnectionPhase.READING_FAULTS,
        ConnectionPhase.RECONNECTING, ConnectionPhase.DISCONNECTING
    )
    val canConnect: Boolean get() = phase in setOf(ConnectionPhase.DISCONNECTED, ConnectionPhase.ERROR, ConnectionPhase.WAITING_START)
    val canDisconnect: Boolean get() = !canConnect && phase != ConnectionPhase.WAITING_PERMISSION
    val isReady: Boolean get() = phase == ConnectionPhase.READY
    val canReadFaults: Boolean get() = phase in setOf(ConnectionPhase.READY, ConnectionPhase.ENGINE_REJECTED, ConnectionPhase.WAITING_ENGINE)
}
