package com.ingenierosweb.jumper.domain

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

data class VictronSubtrend(val samples: Int, val intervalSeconds: Int)
data class VictronTrendConfig(val maxSamples: Int, val subtrends: List<VictronSubtrend>)
data class VictronTrendSample(val reference: Long, val raw: Long?)
data class VictronTrendBlock(val index: Int, val reference: Long, val count: Int,
    val intervalSeconds: Int, val samples: List<VictronTrendSample>)
data class VictronTimeAnchor(val reference: Long, val epochSeconds: Long)
data class VictronHistoricalTime(val epochSeconds: Long?, val quality: String)

data class VictronRegisterDefinition(val register: Int, val name: String, val type: String,
    val scale: Double = 1.0, val unit: String? = null, val interpretation: String? = null) {
    fun rawToValue(raw: Long?): Double? = raw?.let {
        when (interpretation) {
            "auxiliary_mode_required" -> null
            "kelvin_centi" -> it / 100.0 - 273.15
            "cell_voltage_offset" -> 1.7 + it / 100.0
            else -> it / scale
        }
    }
}

/** Wire formats reconstructed from VC6.43.1; missing readings retain their raw time reference. */
object VictronStoredHistory {
    fun catalogue(bytes: ByteArray): List<Int> {
        require(bytes.size == 16) { "Catálogo histórico incompleto" }
        val input = buffer(bytes)
        return List(8) { input.short.toInt() and 65535 }
    }

    fun config(bytes: ByteArray): VictronTrendConfig {
        require(bytes.size == 34) { "Configuración histórica incompleta" }
        val input = buffer(bytes)
        val count = input.get().toInt() and 255
        val maximum = input.get().toInt() and 255
        require(count <= 8 && (count == 0 || maximum > 0))
        val rows = List(8) { VictronSubtrend(input.short.toInt() and 65535, input.short.toInt() and 65535) }.take(count)
        require(rows.all { it.samples == 0 || it.intervalSeconds > 0 })
        return VictronTrendConfig(maximum, rows)
    }

    fun references(bytes: ByteArray): List<Long> {
        require(bytes.size == 32) { "Referencias históricas incompletas" }
        val input = buffer(bytes)
        return List(8) { input.int.toLong() and 0xffffffffL }
    }

    fun request(index: Int, reference: Long, count: Int): ByteArray {
        require(index in 0..7 && reference in 1..0xfffffffdL && count in 1..255)
        return ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
            .put(index.toByte()).putInt(reference.toInt()).put(count.toByte()).array()
    }

    fun cursor(reference: Long): ByteArray {
        require(reference in 0..0xffffffffL)
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(reference.toInt()).array()
    }

    fun reply(bytes: ByteArray, type: String): VictronTrendBlock {
        val width = when (type) { "un8", "sn8" -> 1; "un16", "sn16" -> 2; "un32", "sn32" -> 4
            else -> throw IllegalArgumentException("Tipo de muestras histórico desconocido") }
        require(bytes.size >= 8) { "Respuesta histórica incompleta" }
        val input = buffer(bytes)
        val index = input.get().toInt() and 255
        val reference = input.int.toLong() and 0xffffffffL
        val count = input.get().toInt() and 255
        val interval = input.short.toInt() and 65535
        require(index <= 7 && bytes.size == 8 + width * count) { "Longitud histórica incoherente" }
        require(count == 0 || reference in 1..0xfffffffdL)
        require(count <= 1 || (interval > 0 && reference >= (count - 1L) * interval))
        val signed = type.startsWith("sn")
        val sentinel = (1L shl (width * 8 - if (signed) 1 else 0)) - 1
        val samples = List(count) { sample ->
            val raw = when (width) {
                1 -> if (signed) input.get().toLong() else input.get().toLong() and 255
                2 -> if (signed) input.short.toLong() else input.short.toLong() and 65535
                else -> if (signed) input.int.toLong() else input.int.toLong() and 0xffffffffL
            }
            VictronTrendSample(reference - sample.toLong() * interval, raw.takeUnless { it == sentinel })
        }
        return VictronTrendBlock(index, reference, count, interval, samples)
    }

    fun timeTuples(bytes: ByteArray): List<VictronTimeAnchor> {
        require(bytes.size % 8 == 0 && bytes.size <= 64) { "Página de fechas incompleta" }
        val input = buffer(bytes)
        val anchors = mutableListOf<VictronTimeAnchor>()
        while (input.hasRemaining()) {
            val reference = input.int.toLong() and 0xffffffffL
            val epoch = input.int.toLong() and 0xffffffffL
            if (reference == 0xffffffffL || (reference == 0L && epoch == 0L)) break
            if (epoch != 0xffffffffL && epoch > 0) anchors += VictronTimeAnchor(reference, epoch)
        }
        return anchors
    }

    fun rebootReferences(bytes: ByteArray): List<Long> {
        require(bytes.size % 4 == 0 && bytes.size <= 64) { "Página de reinicios incompleta" }
        val input = buffer(bytes)
        val references = mutableListOf<Long>()
        while (input.hasRemaining()) {
            val reference = input.int.toLong() and 0xffffffffL
            if (reference == 0xffffffffL) break
            references += reference
        }
        return references
    }

    fun timestamp(reference: Long, anchors: List<VictronTimeAnchor>, reboots: List<Long>): VictronHistoricalTime {
        val anchor = anchors.filter { candidate -> reboots.none { reboot ->
            reboot > minOf(reference, candidate.reference) && reboot <= maxOf(reference, candidate.reference)
        } }.minByOrNull { abs(it.reference - reference) }
            ?: return VictronHistoricalTime(null, if (anchors.isEmpty()) "missing_anchor" else "power_gap")
        val epoch = anchor.epochSeconds + reference - anchor.reference
        if (epoch <= 0 || epoch > 0xffffffffL) return VictronHistoricalTime(null, "invalid_anchor")
        return VictronHistoricalTime(epoch, if (reference == anchor.reference) "device_anchor" else "device_anchor_estimate")
    }

    fun definition(register: Int): VictronRegisterDefinition? = definitions[register]

    private fun buffer(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    // Numeric register metadata only. Unknown channels are preserved as raw blocks by the downloader.
    private val definitions = listOf(
        VictronRegisterDefinition(0xed8d, "battery_voltage", "sn16", 100.0, "V"),
        VictronRegisterDefinition(0xed8c, "battery_current", "sn32", 1000.0, "A"),
        VictronRegisterDefinition(0xed8f, "battery_current", "sn16", 10.0, "A"),
        VictronRegisterDefinition(0xed8e, "battery_power", "sn16", 1.0, "W"),
        VictronRegisterDefinition(0xedbb, "solar_voltage", "un16", 100.0, "V"),
        VictronRegisterDefinition(0xedbd, "solar_current", "un16", 10.0, "A"),
        VictronRegisterDefinition(0xedbc, "solar_power", "un32", 100.0, "W"),
        VictronRegisterDefinition(0xedad, "load_current", "un16", 10.0, "A"),
        VictronRegisterDefinition(0xedaa, "load_power", "un16", 1.0, "W"),
        VictronRegisterDefinition(0xeda9, "load_voltage", "un16", 100.0, "V"),
        VictronRegisterDefinition(0xedd7, "charger_current", "sn16", 10.0, "A"),
        VictronRegisterDefinition(0xedd5, "charger_voltage", "un16", 100.0, "V"),
        VictronRegisterDefinition(0xedd6, "charger_power", "un16", 1.0, "W"),
        VictronRegisterDefinition(0xeddb, "charger_temperature", "sn16", 100.0, "°C"),
        VictronRegisterDefinition(0xedec, "battery_temperature", "un16", 100.0, "°C", "kelvin_centi"),
        VictronRegisterDefinition(0xec86, "auxiliary", "un16", interpretation = "auxiliary_mode_required"),
        VictronRegisterDefinition(0xec87, "state_of_charge", "un8", 1.0, "%"),
        VictronRegisterDefinition(0xec88, "battery_temperature", "sn8", 1.0, "°C"),
        VictronRegisterDefinition(0xec89, "load_current", "un8", 10.0, "A"),
        VictronRegisterDefinition(0xec8a, "solar_power", "un16", 1.0, "W"),
        VictronRegisterDefinition(0xec8b, "minimum_cell_voltage", "un8", 100.0, "V", "cell_voltage_offset"),
        VictronRegisterDefinition(0xeeff, "consumed_charge", "sn32", 10.0, "Ah"),
    ).associateBy { it.register }
}
