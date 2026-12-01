package com.ingenierosweb.jumper.application

import com.ingenierosweb.jumper.domain.HeaterUsage
import com.ingenierosweb.jumper.domain.HeaterUsageDraft
import com.ingenierosweb.jumper.domain.HeaterUsageEntry
import com.ingenierosweb.jumper.domain.HeaterUsageSummary
import com.ingenierosweb.jumper.domain.ParkedFuelChange
import java.util.UUID

interface HeaterRepository {
    fun load(): List<HeaterUsageEntry>
    fun save(entries: List<HeaterUsageEntry>)
}

data class HeaterLogResult(val entries: List<HeaterUsageEntry>, val summary: HeaterUsageSummary)

class HeaterLog(private val repository: HeaterRepository) {
    @Synchronized fun load(): HeaterLogResult = result(repository.load().toList())

    @Synchronized fun save(draft: HeaterUsageDraft, id: String? = null, tripId: String? = null,
        parkedDrop: ParkedFuelChange? = null, utc: String): HeaterLogResult {
        val entries = repository.load().toList()
        HeaterUsage.validate(entries)
        require(id == null || entries.any { it.id == id }) { "El registro de calefacción ya no existe" }
        val entry = HeaterUsage.create(entries, draft, id ?: UUID.randomUUID().toString(), utc, tripId, parkedDrop)
        val next = entries.filterNot { it.id == entry.id } + entry
        val result = result(next)
        repository.save(next)
        return result
    }

    @Synchronized fun remove(id: String): HeaterLogResult {
        val entries = repository.load().toList()
        HeaterUsage.validate(entries)
        require(entries.any { it.id == id }) { "El registro de calefacción ya no existe" }
        val next = entries.filterNot { it.id == id }
        val result = result(next)
        repository.save(next)
        return result
    }

    private fun result(entries: List<HeaterUsageEntry>) = HeaterLogResult(entries, HeaterUsage.summary(entries))
}
