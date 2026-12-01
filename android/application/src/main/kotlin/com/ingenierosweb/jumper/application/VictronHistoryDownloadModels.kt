package com.ingenierosweb.jumper.application

data class VictronHistoryDeviceIdentity(
    val instance: Int,
    val productId: Int,
    val serial: String?,
    val model: String?,
    val firmwareHex: String?,
    val hardwareHex: String?,
)

data class VictronHistoryDownloadedSample(
    val reference: Long,
    val raw: Long?,
    val value: Double?,
    val epochSeconds: Long?,
    val timeQuality: String,
)

data class VictronHistoryDownloadRecord(
    val category: String,
    val register: Int,
    val raw: ByteArray,
    val capturedEpochMs: Long,
    val trendIndex: Int? = null,
    val resolution: Int? = null,
    val requestedReference: Long? = null,
    val requestedCount: Int? = null,
    val intervalSeconds: Int? = null,
    val channelRegister: Int? = null,
    val channelName: String? = null,
    val sampleType: String? = null,
    val scale: Double? = null,
    val unit: String? = null,
    val samples: List<VictronHistoryDownloadedSample> = emptyList(),
    val detail: String? = null,
)

data class VictronHistoryDownloadProgress(
    val phase: String,
    val detail: String,
    val blocks: Int = 0,
    val samples: Long = 0,
    val completedEpochMs: Long? = null,
    val channelNumber: Int = 0,
    val channelCount: Int = 0,
    val ranges: List<VictronHistoryRangeProgress> = emptyList(),
    val storedSamples: Long = 0,
    val storedBlocks: Int = 0,
    val oldestEpochMs: Long? = null,
    val newestEpochMs: Long? = null,
    val updatedEpochMs: Long = 0,
)

data class VictronHistoryRangeProgress(
    val channel: Int,
    val resolution: Int,
    val intervalSeconds: Int,
    val expectedSamples: Int,
    val savedSamples: Int = 0,
    val phase: String = "reading",
)

data class VictronHistoryDownloadResult(
    val identity: VictronHistoryDeviceIdentity,
    val blocks: Int,
    val samples: Long,
    val complete: Boolean,
    val unsupportedRegisters: Set<Int>,
    val warnings: List<String>,
)

interface VictronHistoryDownloadSink {
    /** Must reject a serial mismatch before any samples can enter the existing namespace. */
    suspend fun bind(identity: VictronHistoryDeviceIdentity)
    /** Publishes an immutable complete record; false means it was already durable. */
    suspend fun persist(record: VictronHistoryDownloadRecord): Boolean
    /** Only real durable samples count as covered; an empty reply is not a filled range. */
    suspend fun covers(trendIndex: Int, resolution: Int, reference: Long, count: Int, interval: Int): Boolean = false
    suspend fun state(progress: VictronHistoryDownloadProgress)
}
