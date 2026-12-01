package com.ingenierosweb.jumper.domain

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Victron Extra manufacturer Data, revision 2022-12-14. Input excludes company ID. */
object VictronAdvertisement {
    const val MANUFACTURER_ID = 0x02e1

    fun decode(manufacturerId: Int, data: ByteArray, key: ByteArray): VictronMeasurements? {
        if (manufacturerId != MANUFACTURER_ID || key.size != 16 || data.size < 8 || data[0].toInt() != 0x10) return null
        val kind = VictronDeviceKind.entries.firstOrNull { it.recordType == data[4].toInt() } ?: return null
        if (data[7] != key[0]) return null
        val minimumBytes = if (kind == VictronDeviceKind.SMART_SHUNT) 15 else 12
        if (data.size < 8 + minimumBytes) return null
        val nonce = ByteArray(16).apply { this[0] = data[5]; this[1] = data[6] }
        val payload = Cipher.getInstance("AES/CTR/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(nonce))
            doFinal(data.copyOfRange(8, data.size))
        }
        fun bits(start: Int, count: Int): Int {
            var value = 0
            repeat(count) { i -> value = value or (((payload[(start + i) / 8].toInt() ushr ((start + i) % 8)) and 1) shl i) }
            return value
        }
        fun available(start: Int, size: Int, na: Int): Int? = bits(start, size).takeUnless { it == na }
        fun signed(start: Int, size: Int, na: Int, scale: Double): Double? = available(start, size, na)?.let {
            (if (it and (1 shl (size - 1)) != 0) it - (1 shl size) else it) * scale
        }
        val counter = (data[5].toInt() and 255) or ((data[6].toInt() and 255) shl 8)
        val model = (data[2].toInt() and 255) or ((data[3].toInt() and 255) shl 8)
        val rawPayload = payload.joinToString("") { "%02x".format(it.toInt() and 255) }
        return if (kind == VictronDeviceKind.SMART_SOLAR) VictronMeasurements(kind, counter, model,
            batteryVoltageV = signed(16, 16, 0x7fff, 0.01),
            batteryCurrentA = signed(32, 16, 0x7fff, 0.1),
            deviceState = available(0, 8, 255), chargerError = available(8, 8, 255),
            yieldTodayKwh = available(48, 16, 0xffff)?.times(0.01),
            solarPowerW = available(64, 16, 0xffff), loadCurrentA = available(80, 9, 0x1ff)?.times(0.1),
            rawPayloadHex = rawPayload,
        ) else {
            val auxMode = bits(64, 2)
            VictronMeasurements(kind, counter, model,
                batteryVoltageV = signed(16, 16, 0x7fff, 0.01),
                batteryCurrentA = signed(66, 22, 0x3fffff, 0.001),
                stateOfChargePercent = available(108, 10, 0x3ff)?.times(0.1),
                consumedAh = available(88, 20, 0xfffff)?.times(-0.1),
                remainingMinutes = available(0, 16, 0xffff), alarmReason = bits(32, 16),
                auxiliaryMode = auxMode.takeUnless { it == 3 },
                auxiliaryVoltageV = if (auxMode == 0) {
                    val raw = bits(48, 16)
                    (if (raw and 0x8000 != 0) raw - 65536 else raw) * 0.01
                } else null,
                midpointVoltageV = if (auxMode == 1) bits(48, 16) * 0.01 else null,
                temperatureC = if (auxMode == 2) bits(48, 16) * 0.01 - 273.15 else null,
                rawPayloadHex = rawPayload,
            )
        }
    }
}
