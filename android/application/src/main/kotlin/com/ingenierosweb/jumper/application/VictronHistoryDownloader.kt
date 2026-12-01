package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads one configured device; every response is durable before its range can advance. */
class VictronHistoryDownloader(
    private val connection: VictronHistoryConnection,
    private val sink: VictronHistoryDownloadSink,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val unsupported = linkedSetOf<Int>()
    private val warnings = linkedSetOf<String>()
    private var blocks = 0
    private var samples = 0L
    private var complete = true
    private val ranges = mutableListOf<VictronHistoryRangeProgress>()
    private var channelNumber = 0
    private var channelCount = 0
    private var progress: (VictronHistoryDownloadProgress) -> Unit = {}

    suspend fun download(device: VictronDevice, onProgress: (VictronHistoryDownloadProgress) -> Unit = {}): VictronHistoryDownloadResult {
        progress = onProgress
        unsupported.clear(); warnings.clear(); blocks = 0; samples = 0; complete = true
        ranges.clear(); channelNumber = 0; channelCount = 0
        try {
            publish("identifying", "Identificando ${device.kind.label}")
            val (identity, identityRecords) = identify(device.kind)
            sink.bind(identity)
            identityRecords.forEach { (register, raw) -> save(VictronHistoryDownloadRecord("identity", register, raw, clock())) }
            val instance = identity.instance
            publish("statistics", "Leyendo estadísticas guardadas")
            val statistics = if (device.kind == VictronDeviceKind.SMART_SOLAR) listOf(0x104F) + (0x1050..0x106E)
                else (0x0300..0x030B).toList() + (0x030E..0x0311)
            for (register in statistics) optionalRead(instance, register)?.let { raw ->
                save(VictronHistoryDownloadRecord(if (device.kind == VictronDeviceKind.SMART_SOLAR) "solar_daily" else "shunt_counters", register, raw, clock(),
                    detail = "Conservado con el formato nativo del equipo"))
            }
            // AUX trends need this selector; the raw value remains available even when unsupported.
            optionalRead(instance, 0xEEF8)?.let { save(VictronHistoryDownloadRecord("auxiliary_mode", 0xEEF8, it, clock())) }
            val catalogue = optionalRead(instance, 0xEC5D)
            if (catalogue == null) {
                complete = false
                warnings += "El equipo no ofrece el catálogo de tendencias internas"
            } else {
                save(VictronHistoryDownloadRecord("catalogue", 0xEC5D, catalogue, clock()))
                val channels = decode { VictronStoredHistory.catalogue(catalogue) }
                val lastRaw = optionalRead(instance, 0xEC5A)
                val last = lastRaw?.let { unsigned32(it) }
                if (lastRaw != null) save(VictronHistoryDownloadRecord("last_reference", 0xEC5A, lastRaw, clock()))
                if (last == null) { complete = false; warnings += "Falta la referencia temporal actual" }
                val (anchors, reboots) = if (last != null && usableReference(last)) readTimeMetadata(instance, last)
                    else emptyList<VictronTimeAnchor>() to emptyList<Long>()
                channelCount = channels.count { it != 0 && it != 0xFFFF }
                for ((index, register) in channels.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    if (register == 0 || register == 0xFFFF) continue
                    channelNumber++
                    publish("trends", "Descargando canal $channelNumber de $channelCount")
                    val configRaw = optionalRead(instance, 0xEC4A + index)
                    val refsRaw = optionalRead(instance, 0xEC52 + index)
                    if (configRaw == null || refsRaw == null) {
                        complete = false; warnings += "Canal ${index + 1}: configuración no disponible"; continue
                    }
                    save(VictronHistoryDownloadRecord("trend_config", 0xEC4A + index, configRaw, clock(), trendIndex = index, channelRegister = register))
                    save(VictronHistoryDownloadRecord("trend_references", 0xEC52 + index, refsRaw, clock(), trendIndex = index, channelRegister = register))
                    val config = decode { VictronStoredHistory.config(configRaw) }
                    val refs = decode { VictronStoredHistory.references(refsRaw) }
                    val definition = VictronStoredHistory.definition(register)
                    if (definition == null) {
                        complete = false; warnings += "Canal 0x${register.toString(16)}: formato aún no identificado"
                    }
                    for ((resolution, subtrend) in config.subtrends.withIndex()) {
                        if (subtrend.samples == 0) continue
                        try {
                            val latest = if (resolution == 0) last ?: refs[resolution] else refs[resolution]
                            val range = VictronHistoryRangeProgress(index, resolution, subtrend.intervalSeconds, subtrend.samples)
                            ranges += range
                            if (!usableReference(latest)) {
                                finishRange(index, resolution, failed = true)
                                warnings += "Canal ${index + 1}, resolución ${resolution + 1}: hay muestras anunciadas sin una referencia temporal válida"
                                continue
                            }
                            publish("trends", "Leyendo canal $channelNumber de $channelCount")
                            // Native downloads probe just after the next interval boundary, including an exact boundary.
                            val interval = subtrend.intervalSeconds.toLong()
                            val aligned = ((latest + interval - 1) / interval) * interval + 1
                            if (usableReference(aligned)) fetch(instance, index, resolution, register, definition,
                                aligned, 1, subtrend.intervalSeconds, anchors, reboots, probe = true)
                            var remaining = subtrend.samples
                            var cursor = latest
                            while (remaining > 0 && usableReference(cursor)) {
                                currentCoroutineContext().ensureActive()
                                val count = minOf(config.maxSamples, remaining)
                                val received = fetch(instance, index, resolution, register, definition, cursor, count, subtrend.intervalSeconds, anchors, reboots)
                                val position = ranges.indexOfLast { it.channel == index && it.resolution == resolution }
                                val current = ranges[position]
                                ranges[position] = current.copy(savedSamples = minOf(current.expectedSamples, current.savedSamples + received.count),
                                    phase = if (received.count == 0 || (received.count > 1 && received.interval != subtrend.intervalSeconds)) "partial" else current.phase)
                                publish("trends", "Guardando canal $channelNumber de $channelCount")
                                remaining -= if (received.count > 0) received.count else count
                                val next = if (received.count > 0) received.reference - received.count.toLong() *
                                    (received.interval.takeIf { it > 0 } ?: subtrend.intervalSeconds)
                                    else cursor - count.toLong() * subtrend.intervalSeconds
                                if (next >= cursor) throw VictronConnectionFailure("La descarga no avanza")
                                cursor = next
                            }
                            finishRange(index, resolution)
                        } catch (error: VictronQueryTimeout) {
                            finishRange(index, resolution, failed = true)
                            complete = false
                            warnings += "Canal ${index + 1}, resolución ${resolution + 1} (${subtrend.intervalSeconds} s): sin respuesta; se conservan los bloques y se continúa con las demás resoluciones"
                        } catch (error: VictronRegisterUnsupported) {
                            finishRange(index, resolution, failed = true)
                            unsupported += error.register; complete = false
                            warnings += "Canal ${index + 1}, resolución ${resolution + 1}: descarga rechazada por el equipo"
                        }
                    }
                }
            }
            save(VictronHistoryDownloadRecord("capability_summary", 0x0150, byteArrayOf(), clock(),
                detail = "Registros no disponibles: " + unsupported.joinToString { "0x${it.toString(16)}" } +
                    if (warnings.isEmpty()) "" else "; " + warnings.joinToString("; ")))
            val phase = if (complete) "complete" else "partial"
            publish(phase, if (complete) "Histórico disponible guardado; subida automática en cola"
                else "Histórico parcial guardado; ${warnings.firstOrNull() ?: "algunos datos no están disponibles"}", clock())
            return VictronHistoryDownloadResult(identity, blocks, samples, complete, unsupported.toSet(), warnings.toList())
        } catch (error: CancellationException) {
            // The runtime owns cancellation; committed blocks survive without claiming completion.
            throw error
        } catch (error: Exception) {
            publish("error", "Descarga interrumpida; los bloques guardados se conservan")
            throw error
        }
    }

    private suspend fun identify(kind: VictronDeviceKind): Pair<VictronHistoryDeviceIdentity, Map<Int, ByteArray>> {
        val candidates = connection.devices().distinctBy { it.instance }.sortedBy { if (it.type == 1) 0 else 1 }
        if (candidates.isEmpty()) throw VictronConnectionFailure("El equipo no ha publicado ninguna instancia")
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            val productRaw = try {
                connection.subscribe(candidate.instance)
                connection.read(candidate.instance, 0x0100)
            } catch (error: CancellationException) { throw error }
              catch (_: VictronConnectionFailure) { continue }
            val product = try { productId(productRaw) } catch (_: VictronConnectionFailure) { continue }
            val known = when (kind) {
                VictronDeviceKind.SMART_SHUNT -> product in SHUNT_PRODUCTS
                VictronDeviceKind.SMART_SOLAR -> product in SOLAR_PRODUCTS
            }
            if (!known) continue
            val records = linkedMapOf(0x0100 to productRaw)
            for (register in listOf(0x010A, 0x010B, 0x0102, 0x0101)) optionalRead(candidate.instance, register)?.let { records[register] = it }
            return VictronHistoryDeviceIdentity(candidate.instance, product, records[0x010A]?.let(::text),
                records[0x010B]?.let(::text), records[0x0102]?.hex(), records[0x0101]?.hex()) to records
        }
        throw VictronConnectionFailure("No se ha encontrado una identidad ${kind.label} compatible; no se guardan datos de otro equipo")
    }

    private suspend fun readTimeMetadata(instance: Int, last: Long): Pair<List<VictronTimeAnchor>, List<Long>> {
        val anchors = linkedMapOf<Long, VictronTimeAnchor>()
        val reboots = linkedSetOf<Long>()
        val now = clock() / 1000
        val active = if (now in 1_577_836_800L..4_102_444_800L) {
            optionalRequest(instance, 0xEC5F, VictronStoredHistory.cursor(last) + VictronStoredHistory.cursor(now))
        } else optionalRead(instance, 0xEC5F)
        if (active != null) {
            save(VictronHistoryDownloadRecord("active_time_anchor", 0xEC5F, active, clock()))
            decode { VictronStoredHistory.timeTuples(active) }.forEach { anchors[it.reference] = it }
        }
        for (register in listOf(0xEC63, 0xEC64)) {
            var cursor = last
            val seen = mutableSetOf<Long>()
            var pages = 0
            while (usableReference(cursor) && seen.add(cursor)) {
                currentCoroutineContext().ensureActive()
                if (++pages > 4096) throw VictronConnectionFailure("Lista temporal demasiado larga")
                val raw = optionalRequest(instance, register, VictronStoredHistory.cursor(cursor)) ?: break
                save(VictronHistoryDownloadRecord(if (register == 0xEC63) "time_anchors" else "reboots", register, raw, clock(), requestedReference = cursor))
                val references = if (register == 0xEC63) decode { VictronStoredHistory.timeTuples(raw) }.also { page ->
                    page.forEach { anchors[it.reference] = it }
                }.map { it.reference } else decode { VictronStoredHistory.rebootReferences(raw) }.also { reboots += it }
                if (references.isEmpty()) break
                if (references.size < if (register == 0xEC63) 8 else 16) break
                val next = references.last()
                if (next >= cursor || next in seen) {
                    complete = false; warnings += "Lista temporal incompleta: el cursor no avanza"; break
                }
                cursor = next
            }
        }
        return anchors.values.toList() to reboots.toList()
    }

    private suspend fun fetch(instance: Int, index: Int, resolution: Int, register: Int,
        definition: VictronRegisterDefinition?, reference: Long, count: Int,
        expectedInterval: Int, anchors: List<VictronTimeAnchor>, reboots: List<Long>, probe: Boolean = false): FetchedRange {
        if (definition != null && sink.covers(index, resolution, reference, count, expectedInterval)) return FetchedRange(reference, count, expectedInterval)
        val raw = connection.request(instance, 0xEC5B, VictronStoredHistory.request(index, reference, count))
        if (raw.size < 8) throw VictronConnectionFailure("Respuesta histórica incompleta")
        val header = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val receivedIndex = header.get().toInt() and 255
        val receivedRef = header.int.toLong() and 0xffffffffL
        val receivedCount = header.get().toInt() and 255
        val interval = header.short.toInt() and 65535
        if (receivedIndex != index || receivedCount > count || (receivedCount > 0 &&
                (receivedRef > reference || reference - receivedRef >= count.toLong() * maxOf(1, interval, expectedInterval))))
            throw VictronConnectionFailure("La respuesta no corresponde al bloque solicitado")
        if (receivedCount == 0 && !probe) {
            complete = false
            warnings += "El equipo devolvió un bloque vacío dentro del rango anunciado; se conservan los demás datos"
        }
        if (receivedCount > 1 && interval != expectedInterval) {
            complete = false
            warnings += "El equipo cambió la resolución dentro del rango solicitado"
        }
        val block = definition?.let { decode { VictronStoredHistory.reply(raw, it.type) } }
        val points = block?.samples?.map { sample ->
            val time = VictronStoredHistory.timestamp(sample.reference, anchors, reboots)
            VictronHistoryDownloadedSample(sample.reference, sample.raw, definition.rawToValue(sample.raw), time.epochSeconds, time.quality)
        } ?: emptyList()
        save(VictronHistoryDownloadRecord(if (definition == null) "trend_uninterpreted" else "trend", 0xEC5B, raw, clock(),
            trendIndex = index, resolution = resolution, requestedReference = reference, requestedCount = count,
            intervalSeconds = interval, channelRegister = register, channelName = definition?.name,
            sampleType = definition?.type, scale = definition?.scale, unit = definition?.unit, samples = points,
            detail = listOfNotNull(if (probe) "Sondeo previo; no es un rango obligatorio de muestras" else null,
                if (interval != expectedInterval) "Intervalo solicitado: $expectedInterval s; recibido: $interval s" else null)
                .joinToString("; ").takeIf { it.isNotEmpty() }))
        samples += receivedCount
        return FetchedRange(receivedRef, receivedCount, interval)
    }

    private suspend fun optionalRead(instance: Int, register: Int): ByteArray? = try { connection.read(instance, register) }
        catch (error: VictronRegisterUnsupported) { unsupported += error.register; null }

    private suspend fun optionalRequest(instance: Int, register: Int, bytes: ByteArray): ByteArray? =
        try { connection.request(instance, register, bytes) }
        catch (error: VictronRegisterUnsupported) { unsupported += error.register; null }

    private suspend fun save(record: VictronHistoryDownloadRecord) {
        currentCoroutineContext().ensureActive()
        sink.persist(record)
        blocks++
    }
    private suspend fun publish(phase: String, detail: String, completed: Long? = null) {
        val state = VictronHistoryDownloadProgress(phase, detail, blocks, samples, completed,
            channelNumber, channelCount, ranges.toList(), updatedEpochMs = clock())
        sink.state(state)
        progress(state)
    }
    private fun finishRange(channel: Int, resolution: Int, failed: Boolean = false) {
        val position = ranges.indexOfLast { it.channel == channel && it.resolution == resolution }
        if (position < 0) return
        val range = ranges[position]
        val partial = failed || range.phase == "partial" || range.savedSamples < range.expectedSamples
        if (partial) complete = false
        if (!failed && range.savedSamples < range.expectedSamples)
            warnings += "Quedan muestras del rango anunciado sin descargar; se conservan los tramos recibidos"
        ranges[position] = range.copy(phase = if (partial) "partial" else "complete")
    }

    private fun unsigned32(bytes: ByteArray): Long {
        if (bytes.size != 4) throw VictronConnectionFailure("Registro de 32 bits incompleto")
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
    }
    private fun productId(bytes: ByteArray): Int = when (bytes.size) {
        // VC's productid translator: identifier, product:u16LE, reserved flags.
        4 -> {
            if (bytes[0] != 0.toByte()) throw VictronConnectionFailure("Identificador de producto no local")
            (bytes[1].toInt() and 255) or ((bytes[2].toInt() and 255) shl 8)
        }
        // Older VE.Direct MPPTs send the documented two-byte big-endian exception.
        2 -> ((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255)
        else -> throw VictronConnectionFailure("Identidad de producto incompleta")
    }
    private fun text(bytes: ByteArray): String? = bytes.takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)
        .trim().takeIf { it.isNotEmpty() && it.length <= 80 && it.all { char -> !char.isISOControl() } }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun usableReference(value: Long) = value in 1..0xfffffffdL
    private inline fun <T> decode(action: () -> T): T = try { action() }
        catch (error: IllegalArgumentException) { throw VictronConnectionFailure("Formato de histórico no válido", error) }

    private data class FetchedRange(val reference: Long, val count: Int, val interval: Int)

    companion object {
        // Product identities from the official 6.43.1 catalogue; Bluetooth bridge PIDs are excluded.
        private val SHUNT_PRODUCTS = (0xA389..0xA38E).toSet() + setOf(0xC030, 0xC031, 0xC032, 0xC035, 0xC036, 0xC037, 0xC038, 0xC039, 0xC03A)
        private val SOLAR_PRODUCTS = (0xA050..0xA065).toSet() + (0xA068..0xA06E) + setOf(0xA073, 0xA074, 0xA075, 0xA07E, 0xA07F, 0xA080, 0xA081) +
            (0xA102..0xA10E) + setOf(0xA110, 0xA111, 0xA114, 0xA115, 0xA116)
    }
}
