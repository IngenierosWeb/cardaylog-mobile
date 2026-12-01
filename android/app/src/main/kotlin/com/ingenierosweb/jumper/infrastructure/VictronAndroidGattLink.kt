package com.ingenierosweb.jumper.infrastructure

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import com.ingenierosweb.jumper.application.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A single GATT operation in flight; callback failures never become empty readings. */
@SuppressLint("MissingPermission")
class VictronAndroidGattLink(
    private val context: Context,
    private val address: String,
    private val onStatus: (String) -> Unit = {},
) : VictronGattLink {
    private data class Operation(val name: String, val uuid: UUID? = null, val status: Int, val bytes: ByteArray = byteArrayOf())
    private val operations = Channel<Operation>(32)
    private val packets = Channel<VictronGattPacket>(256)
    override val incoming = packets.receiveAsFlow()
    private val lock = Mutex()
    private var connection: BluetoothGatt? = null
    @Volatile private var closed = false
    private var attPayload = 20
    private val characteristics = ConcurrentHashMap<VictronGattChannel, BluetoothGattCharacteristic>()

    private fun event(value: Operation) {
        if (!closed && !operations.trySend(value).isSuccess) abort(IOException("Cola de operaciones Bluetooth saturada"))
    }
    private fun abort(error: IOException) { operations.close(error); packets.close(error) }
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (closed) return
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED)
                event(Operation("connected", status = status))
            else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS)
                abort(IOException("Bluetooth desconectado (código $status)"))
        }
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) { event(Operation("services", status = status)) }
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) attPayload = (mtu - 3).coerceIn(20, 512)
            event(Operation("mtu", status = status))
        }
        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            event(Operation("descriptor", descriptor.characteristic.uuid, status))
        }
        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            event(Operation("write", characteristic.uuid, status))
        }
        @Deprecated("Android 12 callback")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) event(Operation("read", characteristic.uuid, status, characteristic.value?.copyOf() ?: byteArrayOf()))
        }
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            event(Operation("read", characteristic.uuid, status, value.copyOf()))
        }
        @Deprecated("Android 12 callback")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) notification(characteristic.uuid, characteristic.value?.copyOf() ?: byteArrayOf())
        }
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            notification(characteristic.uuid, value.copyOf())
        }
    }

    private fun notification(uuid: UUID, bytes: ByteArray) {
        if (closed) return
        val channel = characteristics.entries.firstOrNull { it.value.uuid == uuid }?.key ?: return
        if (!packets.trySend(VictronGattPacket(channel, bytes)).isSuccess)
            abort(IOException("Recepción Bluetooth saturada; se conserva la descarga parcial"))
    }

    override suspend fun open(): ByteArray {
        check(connection == null && !closed)
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?.takeIf { it.isEnabled } ?: throw IOException("Activa Bluetooth para descargar el histórico")
        val device = adapter.getRemoteDevice(address)
        onStatus("Conectando al equipo por Bluetooth…")
        connection = device.connectGatt(context.applicationContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("Android no ha creado la conexión Bluetooth")
        await("connected")
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            onStatus("Primer enlace: confirma el PIN del equipo en el aviso de Android")
            if (device.bondState != BluetoothDevice.BOND_BONDING && !device.createBond())
                throw IOException("No se pudo iniciar el emparejamiento; revisa el aviso de Android")
            try {
                withTimeout(90_000) {
                    var observedBonding = device.bondState == BluetoothDevice.BOND_BONDING
                    while (device.bondState != BluetoothDevice.BOND_BONDED) {
                        delay(350)
                        if (device.bondState == BluetoothDevice.BOND_BONDING) observedBonding = true
                        if (observedBonding && device.bondState == BluetoothDevice.BOND_NONE)
                            throw IOException("Emparejamiento cancelado o PIN no aceptado; vuelve a sincronizar")
                    }
                }
            } catch (timeout: TimeoutCancellationException) { throw IOException("Emparejamiento pendiente; confirma el PIN y vuelve a sincronizar", timeout) }
        }
        if (connection?.requestMtu(517) == true) await("mtu", allowFailure = true)
        onStatus("Consultando servicios del equipo…")
        if (connection?.discoverServices() != true) throw IOException("No se pudo consultar el equipo")
        await("services")
        val service = listOf("306b0001-b081-4037-83dc-e59fcc3cdfd0", "306b0001-b081-4037-83dc-e59fcc3cdfd1")
            .firstNotNullOfOrNull { connection?.getService(UUID.fromString(it)) }
            ?: throw IOException("Este equipo no ofrece el servicio de históricos Victron")
        for ((channel, prefix) in listOf(VictronGattChannel.CONTROL to "306b0002", VictronGattChannel.LAST to "306b0003", VictronGattChannel.DATA to "306b0004")) {
            val uuid = UUID.fromString(prefix + service.uuid.toString().substring(8))
            val characteristic = service.getCharacteristic(uuid) ?: throw IOException("Falta un canal del servicio Victron")
            characteristics[channel] = characteristic
            if (connection?.setCharacteristicNotification(characteristic, true) != true) throw IOException("Android no activa las notificaciones Victron")
            val descriptor = characteristic.getDescriptor(CCCD) ?: throw IOException("El canal Victron no permite notificaciones")
            val value = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            val started = if (Build.VERSION.SDK_INT >= 33) connection!!.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            else { @Suppress("DEPRECATION") descriptor.value = value; @Suppress("DEPRECATION") connection!!.writeDescriptor(descriptor) }
            if (!started) throw IOException("Android no habilita el canal Victron")
            await("descriptor", characteristic.uuid)
        }
        val control = characteristics.getValue(VictronGattChannel.CONTROL)
        if (connection?.readCharacteristic(control) != true) throw IOException("No se pudo negociar la descarga Victron")
        val negotiated = await("read", control.uuid).bytes.copyOf()
        if (negotiated.size >= 7) {
            val deviceLimit = (negotiated[5].toInt() and 255) or ((negotiated[6].toInt() and 255) shl 8)
            val limit = minOf(deviceLimit, attPayload)
            negotiated[5] = limit.toByte(); negotiated[6] = (limit shr 8).toByte()
        }
        return negotiated
    }

    override suspend fun write(channel: VictronGattChannel, bytes: ByteArray) = lock.withLock {
        if (closed) throw IOException("Conexión Bluetooth cerrada")
        val gatt = connection ?: throw IOException("Conexión Bluetooth no iniciada")
        val characteristic = characteristics[channel] ?: throw IOException("Canal Bluetooth no disponible")
        val writeType = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val started = if (Build.VERSION.SDK_INT >= 33)
            gatt.writeCharacteristic(characteristic, bytes, writeType) == BluetoothStatusCodes.SUCCESS
        else {
            @Suppress("DEPRECATION") characteristic.value = bytes
            characteristic.writeType = writeType
            @Suppress("DEPRECATION") gatt.writeCharacteristic(characteristic)
        }
        if (!started) throw IOException("Android ha rechazado el envío Bluetooth")
        await("write", characteristic.uuid)
        Unit
    }

    private suspend fun await(name: String, uuid: UUID? = null, allowFailure: Boolean = false): Operation {
        try {
            return withTimeout(20_000) {
                val result = operations.receive()
                if (result.name != name || uuid != result.uuid) throw IOException("Respuesta GATT fuera de secuencia")
                if (result.status != BluetoothGatt.GATT_SUCCESS && !allowFailure) {
                    val detail = if (result.status in listOf(5, 8, 15)) "; revisa el emparejamiento y PIN" else ""
                    throw IOException("Operación Bluetooth fallida (código ${result.status})$detail")
                }
                result
            }
        } catch (timeout: TimeoutCancellationException) { throw IOException("El equipo no responde por Bluetooth; se reintentará", timeout) }
    }

    override suspend fun close() {
        closed = true
        val gatt = connection
        connection = null
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        operations.close(); packets.close()
    }
    companion object { private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb") }
}
