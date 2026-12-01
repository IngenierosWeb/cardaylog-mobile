package com.ingenierosweb.jumper.domain

import org.junit.Assert.*
import org.junit.Test

class HeaterUsageTest {
    private val utc = "2026-11-13T12:00:00Z"
    private fun create(draft: HeaterUsageDraft = HeaterUsageDraft(), entries: List<HeaterUsageEntry> = emptyList(),
        id: String = "one", drop: ParkedFuelChange? = null) = HeaterUsage.create(entries, draft, id, utc, null, drop)
    private fun measured(id: String, hours: Double?, liters: Double, price: Double? = null) =
        create(HeaterUsageDraft(hours = hours, measuredLiters = liters, pricePerLiterEur = price), id = id)
    private fun drop() = ParkedFuelChange(
        ParkedFuelPoint(80.0, 100_000.0, "2026-11-12T12:00:00Z", 80.0),
        ParkedFuelPoint(75.0, 100_000.0, "2026-11-13T11:00:00Z", 80.0), 4.0)
    private fun rejected(action: () -> Unit) {
        try { action(); fail("Invalid heater data must be rejected") } catch (_: IllegalArgumentException) { }
    }

    @Test fun daysNeverBecomeAssumedHoursOrAssumedLiters() {
        val pending = create(HeaterUsageDraft(travel = "  Pirineos  ", daysUsed = 3, pricePerLiterEur = 1.5))
        assertEquals("Pirineos", pending.travel)
        assertNull(pending.hours)
        assertNull(pending.liters)
        assertNull(pending.costEur)
        assertEquals(HeaterFuelSource.UNKNOWN, pending.source)
        assertNull(create(HeaterUsageDraft(hours = 8.0)).liters)
        assertNull(create(entries = listOf(measured("m", 4.0, 1.0))).liters)
    }

    @Test fun onlyManualLitersWithHoursTrainTheWeightedReference() {
        val entries = listOf(measured("a", 2.0, 1.0), measured("b", 6.0, 1.0), measured("c", null, 50.0))
        val estimate = create(HeaterUsageDraft(hours = 8.0, pricePerLiterEur = 1.5), entries)
        assertEquals(HeaterFuelSource.ESTIMATED, estimate.source)
        assertEquals(0.25, estimate.referenceRateLph!!, 0.0)
        assertEquals(2.0, estimate.liters!!, 0.0)
        assertEquals(3.0, estimate.costEur!!, 0.0)
        val orientative = create(HeaterUsageDraft(hours = 1.0, useParkedDrop = true, engineOffConfirmed = true),
            entries + estimate, id = "drop", drop = drop())
        assertEquals(0.25, HeaterUsage.summary(entries + estimate + orientative).learnedRateLph!!, 0.0)
    }

    @Test fun editingExcludesItsOldMeasurementAndKeepsOtherEstimatesFrozen() {
        val original = measured("one", 4.0, 2.0, 1.0)
        val estimated = create(HeaterUsageDraft(hours = 4.0, pricePerLiterEur = 2.0), listOf(original), "two")
        val edited = create(HeaterUsageDraft(hours = 4.0), listOf(original, estimated))
        assertEquals(HeaterFuelSource.UNKNOWN, edited.source)
        val replacement = create(HeaterUsageDraft(hours = 4.0, measuredLiters = 1.0), listOf(original, estimated))
        assertEquals(0.25, HeaterUsage.summary(listOf(estimated, replacement)).learnedRateLph!!, 0.0)
        assertEquals(2.0, estimated.liters!!, 0.0)
        assertEquals(4.0, estimated.costEur!!, 0.0)
    }

    @Test fun aFutureMeasurementCannotTrainAnEarlierSavedEstimate() {
        val future = measured("future", 4.0, 2.0).copy(utc = "2026-11-14T12:00:00Z")
        val draft = HeaterUsageDraft(hours = 2.0, pricePerLiterEur = 1.5)
        val earlier = create(draft, listOf(future))
        assertEquals(HeaterFuelSource.UNKNOWN, earlier.source)
        assertNull(earlier.liters)
        assertNull(earlier.costEur)
        val after = HeaterUsage.create(listOf(future), draft, "after", "2026-11-14T12:00:01Z", null, null)
        assertEquals(HeaterFuelSource.ESTIMATED, after.source)
        assertEquals(1.0, after.liters!!, 0.0)
        assertEquals(1.5, after.costEur!!, 0.0)
        val earlierMeasurement = measured("past", 2.0, 0.5)
        val pastOnly = create(draft, listOf(earlierMeasurement, future))
        assertEquals(0.25, pastOnly.referenceRateLph!!, 0.0)
    }

    @Test fun parkedComparisonRequiresConfirmationValidEvidenceAndExclusiveClaim() {
        val draft = HeaterUsageDraft(useParkedDrop = true, engineOffConfirmed = true)
        rejected { create(draft.copy(engineOffConfirmed = false), drop = drop()) }
        rejected { create(draft) }
        rejected { create(draft.copy(measuredLiters = 1.0), drop = drop()) }
        rejected { create(draft, drop = drop().copy(liters = 5.0)) }
        rejected { create(draft, drop = drop().copy(to = drop().to.copy(utc = "2026-11-14T12:00:00Z"))) }
        rejected { create(draft, drop = drop().copy(to = drop().to.copy(odometerKm = 100_001.0))) }
        val assigned = create(draft, drop = drop())
        assertEquals(HeaterFuelSource.STATIONARY_DROP, assigned.source)
        assertEquals(drop().from.utc + "|" + drop().to.utc, assigned.parkedDropKey)
        rejected { create(draft, listOf(assigned), "two", drop()) }
        assertEquals(assigned, create(draft, listOf(assigned), drop = drop()))
        assertNull(HeaterUsage.summary(listOf(assigned)).learnedRateLph)
    }

    @Test fun editingAnAssociatedDropRetainsItsOriginalEvidenceWithoutReassigningTheLatest() {
        val draft = HeaterUsageDraft(useParkedDrop = true, engineOffConfirmed = true)
        val original = create(draft, drop = drop())
        val newerDrop = drop().copy(from = drop().from.copy(percent = 90.0), liters = 12.0)
        for (latest in listOf(null, newerDrop)) {
            val edited = create(draft.copy(travel = "Otro lugar", pricePerLiterEur = 1.5), listOf(original), drop = latest)
            assertEquals(original.parkedDropKey, edited.parkedDropKey)
            assertEquals(original.liters, edited.liters)
            assertEquals(6.0, edited.costEur!!, 0.0)
            assertEquals(HeaterFuelSource.STATIONARY_DROP, edited.source)
        }
        rejected { create(draft.copy(engineOffConfirmed = false), listOf(original)) }
        rejected { create(draft.copy(measuredLiters = 1.0), listOf(original)) }
    }

    @Test fun summariesKeepUnknownsAndUnpricedKnownLitersOutOfPricedCoverage() {
        val first = measured("a", 2.0, 1.0, 1.5)
        val second = measured("b", null, 2.0)
        val pending = create(HeaterUsageDraft(daysUsed = 3), id = "c")
        val estimate = create(HeaterUsageDraft(hours = 2.0, pricePerLiterEur = 2.0), listOf(first), "d")
        val orientative = create(HeaterUsageDraft(useParkedDrop = true, engineOffConfirmed = true), id = "e", drop = drop())
        val summary = HeaterUsage.summary(listOf(first, second, pending, estimate, orientative))
        assertEquals(5, summary.entries)
        assertEquals(7, summary.daysUsed)
        assertEquals(4.0, summary.hours, 0.0)
        assertEquals(8.0, summary.liters!!, 0.0)
        assertEquals(3.5, summary.costEur!!, 0.0)
        assertEquals(2, summary.measuredEntries)
        assertEquals(2, summary.estimatedEntries)
        assertEquals(1, summary.pendingEntries)
        assertEquals(2, summary.pricedEntries)
        assertNull(HeaterUsage.summary(listOf(pending)).liters)
        assertNull(HeaterUsage.summary(listOf(second)).costEur)
        assertNull(HeaterUsage.summary(emptyList()).liters)
    }

    @Test fun draftRejectsRangesNonFiniteValuesAndOverflow() {
        for (days in listOf(0, -1, 367)) rejected { create(HeaterUsageDraft(daysUsed = days)) }
        for (value in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            rejected { create(HeaterUsageDraft(hours = value)) }
            rejected { create(HeaterUsageDraft(measuredLiters = value)) }
            rejected { create(HeaterUsageDraft(pricePerLiterEur = value)) }
        }
        rejected { create(HeaterUsageDraft(daysUsed = 2, hours = 48.1)) }
        rejected { create(HeaterUsageDraft(measuredLiters = Double.MAX_VALUE, pricePerLiterEur = 2.0)) }
        rejected { create(HeaterUsageDraft(travel = "x".repeat(121))) }
        rejected { HeaterUsage.create(emptyList(), HeaterUsageDraft(), "one", "bad", null, null) }
        rejected { HeaterUsage.create(emptyList(), HeaterUsageDraft(), "one", utc, "x".repeat(161), null) }
        assertEquals(48.0, create(HeaterUsageDraft(daysUsed = 2, hours = 48.0)).hours!!, 0.0)
    }

    @Test fun persistedCorruptionAndInconsistentSourceFieldsAreRejected() {
        val good = measured("m", 2.0, 1.0, 1.5)
        val bad = listOf(good.copy(id = ""), good.copy(utc = "bad"), good.copy(travel = " padded "),
            good.copy(daysUsed = 0), good.copy(hours = 25.0), good.copy(liters = Double.NaN),
            good.copy(pricePerLiterEur = Double.POSITIVE_INFINITY), good.copy(referenceRateLph = 0.5),
            good.copy(source = HeaterFuelSource.UNKNOWN), good.copy(source = HeaterFuelSource.ESTIMATED),
            good.copy(source = HeaterFuelSource.STATIONARY_DROP), good.copy(parkedDropKey = "bad"))
        for (entry in bad) rejected { HeaterUsage.validate(listOf(entry)) }
        rejected { HeaterUsage.validate(listOf(good, good)) }
        val estimate = create(HeaterUsageDraft(hours = 4.0), listOf(good))
        rejected { HeaterUsage.validate(listOf(estimate.copy(liters = 3.0))) }
        val assigned = create(HeaterUsageDraft(useParkedDrop = true, engineOffConfirmed = true), drop = drop())
        rejected { HeaterUsage.validate(listOf(assigned, assigned.copy(id = "duplicate"))) }
        rejected { HeaterUsage.validate(listOf(assigned.copy(parkedDropKey = utc + "|" + drop().from.utc))) }
        rejected { HeaterUsage.validate(listOf(assigned.copy(utc = drop().from.utc))) }
    }
}
