package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.VictronRemoteDevice

/** One encrypted connected-device session; Android owns its GATT queue and timeouts. */
interface VictronHistoryConnection {
    suspend fun devices(): List<VictronRemoteDevice>
    suspend fun subscribe(instance: Int)
    suspend fun read(instance: Int, register: Int): ByteArray
    suspend fun request(instance: Int, register: Int, payload: ByteArray): ByteArray
    suspend fun close()
}

open class VictronConnectionFailure(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** No reply to one query; unlike a lost link, later history resolutions may still work. */
class VictronQueryTimeout(val instance: Int?, val register: Int?, cause: Throwable? = null) :
    VictronConnectionFailure("El equipo no respondió a la consulta Bluetooth; se reintentará", cause)

class VictronRegisterUnsupported(val register: Int, val resultCode: Int) :
    VictronConnectionFailure("Registro 0x${register.toString(16)} no disponible (código $resultCode)")
