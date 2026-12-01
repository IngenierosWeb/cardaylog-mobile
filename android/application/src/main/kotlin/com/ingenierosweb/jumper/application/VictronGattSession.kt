package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class VictronGattChannel { CONTROL, DATA, LAST }
data class VictronGattPacket(val channel: VictronGattChannel, val bytes: ByteArray)

/** The platform owns GATT callbacks; this session owns framing and request ordering. */
interface VictronGattLink {
    val incoming: Flow<VictronGattPacket>
    suspend fun open(): ByteArray
    suspend fun write(channel: VictronGattChannel, bytes: ByteArray)
    suspend fun close()
}

class VictronGattSession(private val link: VictronGattLink, private val trace: (String, String) -> Unit = { _, _ -> }) : VictronHistoryConnection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val messages = Channel<VictronRpcMessage>(256)
    private val requests = Mutex()
    private val sends = Mutex()
    private val credits = MutableStateFlow(0)
    private lateinit var info: VictronControlInfo
    private var stopped = false
    @Volatile private var failure: VictronConnectionFailure? = null
    @Volatile private var pending: ((VictronRpcMessage) -> Boolean)? = null

    suspend fun start() {
        check(!::info.isInitialized && !stopped)
        info = VictronGattProtocol.controlInfo(link.open())
        trace("control", "instances=${info.maxInstances}; credits=${info.maxFreeChunks}; chunk=${info.chunkSize}; att=${info.maxAttLength}")
        credits.value = info.maxFreeChunks
        scope.launch {
            try {
                val buffer = ArrayList<Byte>()
                var completeChunks = 0
                link.incoming.collect { packet ->
                    when (packet.channel) {
                        VictronGattChannel.CONTROL -> {
                            val raw = packet.bytes
                            if (raw.isEmpty()) throw VictronConnectionFailure("Control Bluetooth vacío")
                            when (raw[0].toInt() and 255) {
                                0xf9 -> {
                                    if (raw.size != 2) throw VictronConnectionFailure("Créditos Bluetooth incompletos")
                                    credits.update { (it + (raw[1].toInt() and 255)).coerceAtMost(1024) }
                                }
                                0xf8 -> {
                                    if (raw.size != 1) throw VictronConnectionFailure("Control de reinicio incompleto")
                                    buffer.clear()
                                    trace("clear_frame", "El equipo ha descartado el bloque incompleto")
                                }
                                0xf7 -> {
                                    if (raw.size !in 2..3) throw VictronConnectionFailure("Aviso de control Bluetooth incompleto")
                                    val code = (raw[1].toInt() and 255) or
                                        (if (raw.size == 3) (raw[2].toInt() and 255) shl 8 else 0)
                                    trace("control_notice", "code=$code; fatal=${code == 3}")
                                    if (code == 3) throw VictronConnectionFailure("El equipo informa de un error Bluetooth (código $code)")
                                }
                            }
                        }
                        else -> {
                            if (buffer.size + packet.bytes.size > 131072) throw VictronConnectionFailure("Bloque Bluetooth demasiado grande")
                            buffer.addAll(packet.bytes.toList())
                            if (packet.channel == VictronGattChannel.LAST) {
                                val chunk = buffer.toByteArray()
                                buffer.clear()
                                completeChunks++
                                if (completeChunks >= 65) {
                                    link.write(VictronGattChannel.CONTROL, byteArrayOf(0xf9.toByte(), completeChunks.toByte()))
                                    completeChunks = 0
                                }
                                for (message in VictronGattProtocol.decodeMessages(chunk)) {
                                    if (pending?.invoke(message) == true) messages.send(message)
                                }
                            }
                        }
                    }
                }
                if (!stopped) throw VictronConnectionFailure("Enlace Bluetooth interrumpido")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { fail(error) }
        }
        link.write(VictronGattChannel.CONTROL, byteArrayOf(0xfa.toByte(), 0x80.toByte(), 0xff.toByte()))
        link.write(VictronGattChannel.CONTROL, byteArrayOf(0xf9.toByte(), 0x80.toByte()))
        scope.launch {
            try {
                while (isActive) { delay(10_000); send(VictronGattProtocol.keepAlive()) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { fail(error) }
        }
    }

    override suspend fun devices(): List<VictronRemoteDevice> = exchange(VictronGattProtocol.getDevices()) {
        (it as? VictronRpcMessage.DeviceList)?.devices
    }

    override suspend fun subscribe(instance: Int) { requests.withLock { send(VictronGattProtocol.subscribe(instance)) } }

    override suspend fun read(instance: Int, register: Int): ByteArray = value(
        instance, register, VictronGattProtocol.getValues(instance, listOf(register)), null)

    override suspend fun request(instance: Int, register: Int, payload: ByteArray): ByteArray = value(
        instance, register, VictronGattProtocol.setHistory(instance, register, payload), payload)

    private suspend fun value(instance: Int, register: Int, encoded: ByteArray, query: ByteArray?): ByteArray {
        if (query != null && register in setOf(0xec5b, 0xec5f, 0xec63, 0xec64))
            trace("history_query", "register=$register; parameters_le=${query.headerHex(8)}")
        return exchange(encoded, instance, register) { message ->
        when {
            message is VictronRpcMessage.ValueError && message.instance == instance && message.register == register ->
                throw VictronRegisterUnsupported(register, message.error)
            message is VictronRpcMessage.Value && message.instance == instance && message.register == register -> {
                // A late block from a previous range cannot acknowledge the current request.
                if (register == 0xec5b && query != null) {
                    val matches = matchesTrendReply(query, message.bytes)
                    trace(if (matches) "history_reply" else "history_reply_ignored",
                        "query=${query.headerHex(6)}; header=${message.bytes.headerHex(8)}; bytes=${message.bytes.size}")
                    if (matches) message.bytes else null
                } else message.bytes
            }
            else -> null
        }
        }
    }

    private fun ByteArray.headerHex(limit: Int) = take(limit).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun matchesTrendReply(query: ByteArray, reply: ByteArray): Boolean {
        if (query.size != 6 || reply.size < 8 || query[0] != reply[0]) return false
        fun uint(bytes: ByteArray, offset: Int, size: Int): Long = (0 until size).fold(0L) { n, i ->
            n or ((bytes[offset + i].toLong() and 255) shl (8 * i))
        }
        val requested = uint(query, 1, 4)
        val received = uint(reply, 1, 4)
        val count = reply[5].toInt() and 255
        val limit = query[5].toInt() and 255
        if (count > limit) return false
        if (count == 0) return true
        val interval = uint(reply, 6, 2)
        return received <= requested && requested - received < maxOf(1L, interval * limit)
    }

    private suspend fun <T : Any> exchange(payload: ByteArray, instance: Int? = null, register: Int? = null,
        match: (VictronRpcMessage) -> T?): T = requests.withLock {
        checkOpen()
        trace("request", "opcode=${payload[0].toInt() and 255}; instance=$instance; register=$register; bytes=${payload.size}")
        while (messages.tryReceive().isSuccess) { /* discard old unsolicited values */ }
        val opcode = payload[0].toInt() and 255
        pending = { message -> when (message) {
            is VictronRpcMessage.DeviceList -> opcode == 1
            is VictronRpcMessage.Value -> register != null && message.instance == instance && message.register == register
            is VictronRpcMessage.ValueError -> register != null && message.instance == instance && message.register == register
            is VictronRpcMessage.Response -> message.requestOpcode == opcode && (instance == null || message.instance == instance)
            else -> false
        } }
        try {
            send(payload)
            withTimeout(12_000) {
                while (true) {
                    val message = messages.receive()
                    val result = match(message)
                    if (result != null) {
                        trace("reply", if (message is VictronRpcMessage.Value) "register=${message.register}; bytes=${message.bytes.size}" else "reply received")
                        return@withTimeout result
                    }
                    if (message is VictronRpcMessage.Response && message.result != 0 &&
                        message.requestOpcode == (payload[0].toInt() and 255) && (instance == null || message.instance == instance))
                        throw VictronConnectionFailure("El equipo ha rechazado la consulta (código ${message.result})")
                }
                @Suppress("UNREACHABLE_CODE") error("unreachable")
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw VictronQueryTimeout(instance, register, timeout)
        } finally {
            pending = null
        }
    }

    private suspend fun send(payload: ByteArray) = sends.withLock {
        checkOpen()
        try { withTimeout(12_000) { credits.first { it > 0 } } }
        catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw VictronConnectionFailure("El equipo no concede más bloques Bluetooth", timeout)
        }
        checkOpen()
        credits.update { it - 1 }
        for (fragment in VictronGattProtocol.fragments(payload, info)) {
            link.write(if (fragment.last) VictronGattChannel.LAST else VictronGattChannel.DATA, fragment.bytes)
        }
    }

    private fun checkOpen() {
        failure?.let { throw it }
        if (stopped || !::info.isInitialized) throw VictronConnectionFailure("Sesión Bluetooth cerrada")
    }
    private fun fail(error: Exception) {
        trace("session_error", "${error.javaClass.simpleName}: ${(error.message ?: "sin detalle").take(180)}")
        failure = if (error is VictronConnectionFailure) error else VictronConnectionFailure("Respuesta Bluetooth no válida", error)
        messages.close(failure)
    }
    override suspend fun close() {
        stopped = true
        scope.cancel()
        messages.close()
        link.close()
    }
}
