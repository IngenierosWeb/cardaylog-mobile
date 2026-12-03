package com.ingenierosweb.jumper.infrastructure

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import com.ingenierosweb.jumper.domain.ObdProtocol
import com.ingenierosweb.jumper.domain.ProfileDiagnosticRead
import com.ingenierosweb.jumper.domain.ProfileReadCommand
import com.ingenierosweb.jumper.domain.ProfileRoute
import com.ingenierosweb.jumper.domain.ElmPromptFramer
import com.ingenierosweb.jumper.domain.VinAccess
import com.ingenierosweb.jumper.domain.VehicleProfile
import com.ingenierosweb.jumper.domain.ReadOnlyCommandPolicy
import com.ingenierosweb.jumper.application.ConnectionPhase
import com.ingenierosweb.jumper.application.ConnectionStatus
import com.ingenierosweb.jumper.application.ExchangeDeadline
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Owns one GATT connection and correlates its serialized ELM exchanges. */
@SuppressLint("MissingPermission")
class BleElmTransport(private val context: Context, private val repository: AppRepository,
    diagnostics: DiagnosticStore = repository.store, private val disconnected: () -> Unit = {}) {
    companion object {
        val SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        private val TX = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        private val RX = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        private val CCC = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
    private val requestLock = Mutex()
    private val reportedEcus = com.ingenierosweb.jumper.domain.ObservedDiagnosticEcus()
    fun observedEcus() = reportedEcus.snapshot()
    fun identitySources() = reportedEcus.identitySources()
    fun confirmIdentitySource(ecu: String) = reportedEcus.confirmIdentitySource(ecu)
    private val connectionId = UUID.randomUUID().toString().take(8)
    private val session = repository.beginLink()
    private val generation = session.first
    private val address = session.second
    @Volatile private var closed = false
    @Volatile private var diagnostics = diagnostics
    var vinAccess: VinAccess? = null
    var ecuIdentificationProfile: VehicleProfile? = null
    var faultTargetHeader: String? = null
    fun attachDiagnostics(store: DiagnosticStore) { diagnostics = store }
    private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null
    private val ready = CompletableDeferred<Unit>()
    private val subscribed = CompletableDeferred<Unit>()
    private val terminated = CompletableDeferred<Exception>()
    private var writeResult: CompletableDeferred<Unit>? = null
    private val received = Channel<ByteArray>(64)
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (closed) return
            diagnostics.event("gatt_state", "link=$connectionId status=$status state=$state")
            if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
                repository.setConnection(ConnectionStatus(ConnectionPhase.DISCOVERING, "Adaptador encontrado. Buscando el servicio de datos."))
                if (!g.discoverServices()) ready.completeExceptionally(IllegalStateException("No se inicia el descubrimiento GATT"))
            } else if (state == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                if (!repository.markLinkClosed(generation)) return
                if (repository.state.value.connectionStatus.phase != ConnectionPhase.DISCONNECTING)
                    repository.setConnection(ConnectionStatus(ConnectionPhase.RECONNECTING, "Se ha perdido el enlace Bluetooth. Se suspende la captura del vehículo."))
                disconnected()
                val error = IllegalStateException("BLE desconectado (GATT $status)")
                terminated.complete(error)
                ready.completeExceptionally(error); subscribed.completeExceptionally(error)
                writeResult?.completeExceptionally(error); received.close(error)
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (closed) return
            val service = g.getService(SERVICE)
            tx = service?.getCharacteristic(TX)
            val rx = service?.getCharacteristic(RX)
            if (status != 0 || tx == null || rx == null) {
                ready.completeExceptionally(IllegalStateException("No se encuentra el servicio Nordic UART")); return
            }
            ready.complete(Unit)
        }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (closed) return
            if (status == 0) subscribed.complete(Unit)
            else subscribed.completeExceptionally(IllegalStateException("No se pueden activar notificaciones BLE: $status"))
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (closed) return
            if (status == 0) writeResult?.complete(Unit)
            else writeResult?.completeExceptionally(IllegalStateException("Escritura BLE rechazada: $status"))
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) { onBytes(value) }
        @Deprecated("Android 12 callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) onBytes(characteristic.value)
        }
    }
    private fun onBytes(bytes: ByteArray) {
        if (closed) return
        val sent = received.trySend(bytes.copyOf())
        if (sent.isFailure && !sent.isClosed) {
            received.close(IllegalStateException("Cola BLE llena")); diagnostics.event("gatt_overflow", "Cola de recepción BLE llena")
        }
    }
    suspend fun connect(address: String) = ExchangeDeadline.run(45_000, "El adaptador no ha completado la conexión Bluetooth en 45 segundos") {
        check(!closed) { "Enlace BLE cerrado" }
        check(normalizeBluetoothAddress(address) == this.address && repository.state.value.linkedAddress == this.address) { "El adaptador ha cambiado; vuelve a conectar" }
        diagnostics.event("gatt_connect", "link=$connectionId")
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        check(adapter != null && adapter.isEnabled) { "Activa Bluetooth en el móvil" }
        val device = adapter.getRemoteDevice(normalizeBluetoothAddress(address))
        if (device.bondState == BluetoothDevice.BOND_NONE) {
            repository.setConnection(ConnectionStatus(ConnectionPhase.PAIRING, "Acepta el emparejamiento en Android. Pulsa el botón del adaptador si lo solicita."))
            check(device.createBond()) { "Pulsa el botón del OpenDiag para permitir el emparejamiento" }
            repeat(100) { if (device.bondState != BluetoothDevice.BOND_BONDED) delay(250) }
            check(device.bondState == BluetoothDevice.BOND_BONDED) { "No se completó el emparejamiento. Pulsa el botón del OpenDiag y vuelve a conectar" }
        }
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        ready.await()
        repository.setConnection(ConnectionStatus(ConnectionPhase.SUBSCRIBING, "Enlace Bluetooth abierto. Activando la recepción de datos."))
        val connection = checkNotNull(gatt)
        val rx = checkNotNull(connection.getService(SERVICE)?.getCharacteristic(RX))
        check(connection.setCharacteristicNotification(rx, true))
        val descriptor = checkNotNull(rx.getDescriptor(CCC))
        if (Build.VERSION.SDK_INT >= 33) {
            check(connection.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS)
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            check(connection.writeDescriptor(descriptor))
        }
        subscribed.await()
    }
    suspend fun awaitRetry(delayMs: Long) {
        val failure = withTimeoutOrNull(delayMs) { terminated.await() }
        if (failure != null) throw failure
    }
    internal suspend fun requestProfileSignal(signal: com.ingenierosweb.jumper.domain.ProfileSignal, ecu: String,
        header: String, protocol: com.ingenierosweb.jumper.domain.ObdProtocol, current: () -> Boolean): String? {
        // Routing is derived locally from the address that replied on this connection.
        if (!current()) return null
        vinAccess = if (protocol in setOf(com.ingenierosweb.jumper.domain.ObdProtocol.KWP_FAST,
            com.ingenierosweb.jumper.domain.ObdProtocol.KWP_SLOW)) VinAccess.KWP_PHYSICAL else VinAccess.CAN_PHYSICAL
        try {
            val configured = request(header)
            if (configured.trim().trimEnd('>').trim() != "OK" || !current()) return null
            return exchange(signal.command, 4_000, signal, ecu, current)
        } finally {
            vinAccess = null
            restoreProfileRouting(protocol)
        }
    }

    internal suspend fun requestProfileDiagnostic(read: ProfileDiagnosticRead, route: ProfileRoute, ecu: String,
        protocol: ObdProtocol, remainingMs: Long, current: () -> Boolean): String? {
        if (!current()) return null
        try {
            for (step in route.preparation()) {
                if (!current() || exchange(step.command, 4_000, step, ecu, current).trim().trimEnd('>').trim() != "OK") return null
            }
            val reply = exchange(route.command, 4_000, route, ecu, current)
            if (reply.trim().trimEnd('>').trim() != "OK" || !current()) return null
            route.receiveFilter()?.let { filter ->
                val accepted = exchange(filter.command, 4_000, filter, ecu, current)
                if (accepted.trim().trimEnd('>').trim() != "OK" || !current()) return null
            }
            val timeout = if (read.format == com.ingenierosweb.jumper.domain.DiagnosticFormat.DTC) 65_000L else 8_000L
            return exchange(read.command, minOf(timeout, remainingMs), read, ecu, current)
        } finally {
            if (route.switchesBus && !closed) restoreStandardBus(protocol)
            else restoreProfileRouting(protocol, route.resetFilter())
        }
    }

    internal suspend fun restoreStandardBus(protocol: ObdProtocol) {
        if (closed) return
        try {
            for (command in com.ingenierosweb.jumper.domain.StandardObdProtocol.initialization(protocol)) {
                val lines = request(command).replace('>', '\n').lineSequence().map(String::trim)
                    .filter { it.isNotEmpty() && it != command }.toList()
                val ok = if (command == "ATZ") lines.singleOrNull()?.matches(Regex("(ELM327|STN[0-9]+|OPENDIAG)\\b.*", RegexOption.IGNORE_CASE)) == true
                    else lines == listOf("OK")
                check(ok) { "El adaptador no pudo restaurar la conexión OBD" }
            }
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    private suspend fun restoreProfileRouting(protocol: ObdProtocol, filterReset: ProfileReadCommand? = null) {
        if (closed) return
        try {
            if (filterReset != null) {
                val reply = exchange(filterReset.command, 4_000, filterReset)
                check(reply.trim().trimEnd('>').trim() == "OK") { "El adaptador no ha restaurado la recepción OBD" }
            }
            val restored = request(protocol.header)
            check(restored.trim().trimEnd('>').trim() == "OK") { "El adaptador no ha restablecido la dirección OBD" }
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    suspend fun request(command: String, timeoutMs: Long = 10_000): String = exchange(command, timeoutMs)

    internal suspend fun requestIdentity(step: ProfileReadCommand, current: () -> Boolean) =
        exchange(step.command, 8_000, step, current = current)

    private suspend fun exchange(command: String, timeoutMs: Long,
        signal: ProfileReadCommand? = null, ecu: String = "",
        current: () -> Boolean = { true }): String = requestLock.withLock {
        val allowed = if (signal == null) {
            ReadOnlyCommandPolicy.isAllowed(command, vinAccess, ecuIdentificationProfile, faultTargetHeader)
        } else {
            current() && signal.command == command && ecuIdentificationProfile == null && faultTargetHeader == null
        }
        check(allowed) { "Comando fuera del perfil de solo lectura" }
        check(!closed && !terminated.isCompleted) { "Enlace BLE cerrado" }
        try {
            ExchangeDeadline.run(timeoutMs, "El adaptador no ha respondido a ${if (signal == null) command else "la lectura del perfil"} en ${timeoutMs / 1000} segundos") {
                while (true) {
                    val stale = received.tryReceive().getOrNull() ?: break
                    if (signal == null) {
                        diagnostics.trace("RX_STALE_HEX", stale.joinToString("") { "%02X".format(it) })
                    }
                }
                if (signal == null) {
                    diagnostics.trace("TX", command)
                }
                val connection = checkNotNull(gatt)
                val characteristic = checkNotNull(tx)
                val bytes = (command + "\r").toByteArray(Charsets.US_ASCII)
                bytes.asList().chunked(20).forEach { chunk ->
                    check(current()) { "Ha cambiado la autorización del perfil" }
                    val result = CompletableDeferred<Unit>(); writeResult = result
                    val value = chunk.toByteArray()
                    if (Build.VERSION.SDK_INT >= 33) {
                        val status = connection.writeCharacteristic(characteristic, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                        check(status == BluetoothStatusCodes.SUCCESS) { "Android rechazó la escritura BLE (código $status). Se cierra el enlace antes de reintentar." }
                    } else {
                        @Suppress("DEPRECATION")
                        characteristic.value = value
                        characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        @Suppress("DEPRECATION")
                        check(connection.writeCharacteristic(characteristic)) { "Android rechazó la escritura BLE. Se cierra el enlace antes de reintentar." }
                    }
                    result.await()
                }
                val framer = ElmPromptFramer()
                var accepted: String? = null
                while (accepted == null) {
                    val chunk = received.receive()
                    if (signal == null) {
                        diagnostics.trace("RX_CHUNK_HEX", chunk.joinToString("") { "%02X".format(it) })
                    }
                    for (response in framer.append(chunk.toString(Charsets.US_ASCII))) {
                        val matches = signal?.matches(response, ecu) ?: ReadOnlyCommandPolicy.matches(command, response, vinAccess, ecuIdentificationProfile, faultTargetHeader)
                        if (accepted == null && matches) {
                            accepted = response
                        } else if (signal == null) {
                            diagnostics.trace("RX_IGNORED", "link=$connectionId expected=$command response=$response")
                        }
                    }
                }
                val answer = checkNotNull(accepted)
                if (signal == null) {
                    reportedEcus.record(command, answer)
                    diagnostics.trace("RX", answer)
                    repository.update { it.copy(lastTrace = "$command → " + answer.replace("\r", " ").replace("\n", " ").take(160)) }
                }
                answer
            }
        } catch (error: Exception) {
            // A timed-out write may still produce a reply. Never reuse that stream for another command.
            close()
            throw error
        }
    }
    fun close() {
        if (closed) return
        closed = true
        disconnected()
        val error = IllegalStateException("Enlace BLE cerrado")
        terminated.complete(error)
        ready.completeExceptionally(error); subscribed.completeExceptionally(error)
        writeResult?.completeExceptionally(error)
        repository.markLinkClosed(generation)
        runCatching { diagnostics.event("gatt_close", "link=$connectionId") }
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null; received.close()
    }
    fun publishProtocol(protocol: com.ingenierosweb.jumper.domain.ObdProtocol?, source: String) {
        reportedEcus.select(protocol)
        check(repository.publishLinkProtocol(generation, protocol, source)) { "El enlace ha caducado antes de verificar el protocolo" }
    }
    fun confirmIdentity(vehicle: com.ingenierosweb.jumper.domain.Vehicle, protocol: com.ingenierosweb.jumper.domain.ObdProtocol, source: String) {
        check(repository.commitLinkIdentity(generation, vehicle.id, protocol, source)) { "El enlace ha caducado antes de verificar el vehículo" }
    }
    fun offerIdentification(value: com.ingenierosweb.jumper.domain.VehicleIdentification) {
        check(repository.offerLinkIdentification(generation, value)) { "La lectura del VIN pertenece a un enlace cerrado" }
    }
}
