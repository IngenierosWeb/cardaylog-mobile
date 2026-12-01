package com.ingenierosweb.jumper.domain

data class VictronControlInfo(val flags: Int, val maxInstances: Int, val maxFreeChunks: Int,
    val chunkSize: Int, val maxAttLength: Int)
data class VictronGattFragment(val last: Boolean, val bytes: ByteArray)
data class VictronRemoteDevice(val instance: Int, val type: Int)

sealed interface VictronRpcMessage {
    data class DeviceList(val devices: List<VictronRemoteDevice>) : VictronRpcMessage
    data class Response(val instance: Int, val requestOpcode: Int, val result: Int) : VictronRpcMessage
    data class Value(val instance: Int, val register: Int, val bytes: ByteArray) : VictronRpcMessage
    data class ValueError(val instance: Int, val register: Int, val error: Int) : VictronRpcMessage
    data class Other(val opcode: Int, val fields: List<Any?>) : VictronRpcMessage
}

/** VE.Smart messages are CBOR sequences; LastData terminates a complete transport chunk. */
object VictronGattProtocol {
    fun controlInfo(bytes: ByteArray): VictronControlInfo {
        require(bytes.size == 5 || bytes.size in 7..64) { "Control Bluetooth incompleto" }
        val chunk = bytes[4].toInt() and 255
        val att = if (bytes.size >= 7) (bytes[5].toInt() and 255) or ((bytes[6].toInt() and 255) shl 8) else 20
        require(chunk > 0 && att in 1..512) { "Límites Bluetooth inválidos" }
        return VictronControlInfo(bytes[0].toInt() and 255,
            (bytes[1].toInt() and 255) or ((bytes[2].toInt() and 255) shl 8),
            bytes[3].toInt() and 255, chunk, maxOf(20, att))
    }

    fun fragments(payload: ByteArray, info: VictronControlInfo): List<VictronGattFragment> {
        require(payload.isNotEmpty() && payload.size <= info.chunkSize && info.maxAttLength > 0)
        return payload.indices.step(info.maxAttLength).map { start ->
            val end = minOf(start + info.maxAttLength, payload.size)
            VictronGattFragment(end == payload.size, payload.copyOfRange(start, end))
        }
    }

    fun getDevices(): ByteArray = sequence(1L)
    fun subscribe(instance: Int): ByteArray = sequence(3L, instance(instance))
    fun getValues(instance: Int, registers: List<Int>): ByteArray {
        require(registers.isNotEmpty() && registers.size <= 128)
        require(registers.all { it in 0..65535 })
        return sequence(5L, instance(instance), registers.map { it.toLong() })
    }

    fun setHistory(instance: Int, register: Int, payload: ByteArray): ByteArray {
        require(register in setOf(0xec5b, 0xec5f, 0xec63, 0xec64)) { "Registro de escritura no permitido" }
        require(payload.size == when (register) { 0xec5b -> 6; 0xec5f -> 8; else -> 4 })
        return sequence(6L, instance(instance), listOf(register.toLong(), payload))
    }

    fun keepAlive(): ByteArray = sequence(6L, 0L, listOf(0x93L, byteArrayOf(0x10, 0x27)))

    fun decodeMessages(bytes: ByteArray): List<VictronRpcMessage> {
        require(bytes.isNotEmpty() && bytes.size <= 65536) { "Bloque Bluetooth vacío o demasiado grande" }
        val reader = Reader(bytes)
        val result = mutableListOf<VictronRpcMessage>()
        while (!reader.finished()) {
            require(result.size < 2048)
            val opcode = number(reader.read())
            require(opcode in setOf(2, 7, 8, 9, 13, 14, 15, 16)) { "Opcode Bluetooth desconocido" }
            val arity = when (opcode) { 2 -> 1; 13 -> 2; else -> 3 }
            val fields = List(arity) { reader.read() }
            result += when (opcode) {
                2 -> {
                    val values = fields[0] as? List<*> ?: errorFormat()
                    require(values.size % 2 == 0)
                    VictronRpcMessage.DeviceList(values.chunked(2).map {
                        VictronRemoteDevice(unsignedNumber(it[0]), unsignedNumber(it[1]))
                    })
                }
                7 -> VictronRpcMessage.Response(unsignedNumber(fields[0]), unsignedNumber(fields[1]), number(fields[2]))
                8 -> VictronRpcMessage.Value(unsignedNumber(fields[0]), unsignedNumber(fields[1]), fields[2] as? ByteArray ?: errorFormat())
                9 -> VictronRpcMessage.ValueError(unsignedNumber(fields[0]), unsignedNumber(fields[1]), number(fields[2]))
                else -> VictronRpcMessage.Other(opcode, fields)
            }
        }
        return result
    }

    private fun instance(value: Int): Long { require(value in 0..65535); return value.toLong() }
    private fun number(value: Any?): Int {
        val integer = value as? Long ?: errorFormat()
        require(integer in Int.MIN_VALUE..Int.MAX_VALUE)
        return integer.toInt()
    }
    private fun unsignedNumber(value: Any?): Int = number(value).also { require(it in 0..65535) }
    private fun errorFormat(): Nothing = throw IllegalArgumentException("Mensaje Bluetooth no válido")

    private fun sequence(vararg values: Any): ByteArray = ByteSink().apply {
        values.forEach { encode(it, this) }
    }.toByteArray()

    private fun encode(value: Any, output: ByteSink) {
        when (value) {
            is Long -> { require(value >= 0); head(0, value, output) }
            is ByteArray -> { head(2, value.size.toLong(), output); output.write(value) }
            is List<*> -> { head(4, value.size.toLong(), output); value.forEach { encode(requireNotNull(it), output) } }
            else -> errorFormat()
        }
    }

    private fun head(major: Int, value: Long, output: ByteSink) {
        val width = when { value < 24 -> 0; value <= 255 -> 1; value <= 65535 -> 2; value <= 0xffffffffL -> 4; else -> 8 }
        output.write((major shl 5) or when (width) { 0 -> value.toInt(); 1 -> 24; 2 -> 25; 4 -> 26; else -> 27 })
        for (index in width - 1 downTo 0) output.write((value ushr (index * 8)).toInt() and 255)
    }

    private class Reader(private val bytes: ByteArray) {
        private var position = 0
        private var items = 0
        fun finished() = position == bytes.size
        private fun byte(): Int { require(position < bytes.size) { "CBOR truncado" }; return bytes[position++].toInt() and 255 }
        private fun length(info: Int): Long {
            if (info < 24) return info.toLong()
            val width = when (info) { 24 -> 1; 25 -> 2; 26 -> 4; 27 -> 8; else -> errorFormat() }
            var value = 0L
            repeat(width) { index ->
                val part = byte()
                require(width != 8 || index != 0 || part < 128) { "Entero CBOR fuera de rango" }
                value = (value shl 8) or part.toLong()
            }
            return value
        }
        fun read(depth: Int = 0): Any? {
            require(depth <= 12 && ++items <= 4096) { "Estructura CBOR excesiva" }
            val initial = byte()
            val major = initial ushr 5
            val info = initial and 31
            if (major == 7) return when (info) {
                20 -> false; 21 -> true; 22, 23 -> null
                24 -> byte()
                25 -> { val bits = (byte() shl 8) or byte(); half(bits) }
                26 -> { var bits = 0; repeat(4) { bits = (bits shl 8) or byte() }; Float.fromBits(bits).toDouble() }
                27 -> { var bits = 0L; repeat(8) { bits = (bits shl 8) or byte().toLong() }; Double.fromBits(bits) }
                else -> if (info < 20) info else errorFormat()
            }
            if (info == 31) return indefinite(major, depth)
            val size = length(info)
            return when (major) {
                0 -> size
                1 -> -1L - size
                2, 3 -> {
                    require(size <= bytes.size - position)
                    val raw = bytes.copyOfRange(position, position + size.toInt()); position += size.toInt()
                    if (major == 2) raw else raw.toString(Charsets.UTF_8)
                }
                4 -> { require(size <= 2048); List(size.toInt()) { read(depth + 1) } }
                5 -> {
                    require(size <= 1024)
                    buildMap<Any?, Any?> { repeat(size.toInt()) { put(read(depth + 1), read(depth + 1)) } }
                }
                6 -> read(depth + 1)
                else -> errorFormat()
            }
        }
        private fun indefinite(major: Int, depth: Int): Any {
            require(major in 2..5)
            val parts = mutableListOf<Any?>()
            while (true) {
                require(position < bytes.size && parts.size < 2048)
                if ((bytes[position].toInt() and 255) == 255) { position++; break }
                parts += read(depth + 1)
            }
            return when (major) {
                2 -> ByteSink().apply { parts.forEach { write(it as? ByteArray ?: errorFormat()) } }.toByteArray()
                3 -> parts.joinToString("") { it as? String ?: errorFormat() }
                4 -> parts
                else -> {
                    require(parts.size % 2 == 0)
                    parts.chunked(2).associate { it[0] to it[1] }
                }
            }
        }
        private fun half(bits: Int): Double {
            val sign = if (bits and 0x8000 == 0) 1.0 else -1.0
            val exp = (bits ushr 10) and 31
            val fraction = bits and 1023
            return when (exp) {
                0 -> sign * Math.scalb(fraction.toDouble(), -24)
                31 -> if (fraction == 0) sign * Double.POSITIVE_INFINITY else Double.NaN
                else -> sign * Math.scalb((1024 + fraction).toDouble(), exp - 25)
            }
        }
    }

    private class ByteSink {
        private val bytes = mutableListOf<Byte>()
        fun write(value: Int) { bytes += value.toByte() }
        fun write(value: ByteArray) { bytes.addAll(value.toList()) }
        fun toByteArray(): ByteArray = bytes.toByteArray()
    }
}
