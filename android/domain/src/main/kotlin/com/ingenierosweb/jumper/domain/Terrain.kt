package com.ingenierosweb.jumper.domain

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

data class GpsSample(
    val elapsedMs: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Double?,
    val speedKmh: Double? = null,
    val speedAccuracyMs: Double? = null,
    val altitudeM: Double? = null,
    val verticalAccuracyM: Double? = null,
    val altitudeReference: String = "WGS84",
)

data class ElevationPoint(val distanceKm: Double, val altitudeM: Double)

data class TerrainSnapshot(
    val distanceKm: Double = 0.0,
    val ascentM: Double = 0.0,
    val descentM: Double = 0.0,
    val altitudeM: Double? = null,
    val verticalAccuracyM: Double? = null,
    val altitudeReference: String = "WGS84",
    val gradePercent: Double? = null,
    val slopeLabel: String = "Sin altitud",
    val elevationCoverageKm: Double = 0.0,
    val distanceCoveredSeconds: Double = 0.0,
    val movingSeconds: Double = 0.0,
    val stoppedSeconds: Double = 0.0,
    val maxSpeedKmh: Double = 0.0,
    val profile: List<ElevationPoint> = emptyList(),
)

/**
 * Horizontal WGS84 fixes use a spherical haversine (mean Earth radius 6,371,008.8 m).
 * Derived terrain requires a known vertical datum and <=10 m vertical accuracy. It
 * uses a three-fix median, a >=3 m / twice-combined-uncertainty deadband and a
 * >=100 m grade window. This deliberately undercounts small hills and rejects noise.
 * The UI profile holds at most 512 points from the latest continuous datum segment;
 * original samples and earlier segments belong in the trip recorder.
 */
class TerrainTracker(initial: TerrainSnapshot = TerrainSnapshot()) {
    var snapshot: TerrainSnapshot = initial
        private set

    private var lastElapsedMs: Long? = null
    private var previous: GpsSample? = null
    private var distanceAnchor: GpsSample? = null
    private var elevationReference: String? = null
    private val altitudeWindow = ArrayDeque<HeightFix>()
    private val gradeWindow = ArrayDeque<HeightFix>()
    private var ascentAnchor: HeightFix? = null
    private val profile = initial.profile.takeLast(MAX_PROFILE_POINTS).toMutableList()
    private var profileSpacingM = 5.0

    fun add(sample: GpsSample): TerrainSnapshot {
        if (sample.elapsedMs < 0 || lastElapsedMs?.let { sample.elapsedMs <= it } == true) return snapshot
        lastElapsedMs = sample.elapsedMs
        val rawAltitude = sample.altitudeM?.takeIf { it.isFinite() }
        val verticalAccuracy = sample.verticalAccuracyM?.takeIf { it.isFinite() && it >= 0.0 }
        snapshot = snapshot.copy(
            altitudeM = rawAltitude,
            verticalAccuracyM = verticalAccuracy,
            altitudeReference = sample.altitudeReference,
            gradePercent = null,
            slopeLabel = if (rawAltitude == null) "Sin altitud" else "Altitud imprecisa",
        )

        if (!sample.hasUsablePosition()) {
            previous = null
            distanceAnchor = null
            resetElevation()
            return snapshot
        }

        val prior = previous
        previous = sample
        val seconds = prior?.let { (sample.elapsedMs - it.elapsedMs) / 1000.0 }
        if (prior == null || seconds == null || seconds > MAX_GAP_SECONDS) {
            distanceAnchor = sample
            resetElevation()
            updateElevation(sample, 0.0)
            return snapshot
        }

        val directDistanceM = distanceM(prior, sample)
        if (directDistanceM / seconds > MAX_SPEED_MS) {
            distanceAnchor = sample
            resetElevation()
            updateElevation(sample, 0.0)
            return snapshot
        }

        val speed = sample.usableSpeedKmh()
        val anchor = distanceAnchor ?: prior
        val displacementM = distanceM(anchor, sample)
        val deadbandM = max(5.0, hypot(anchor.accuracyM!!, sample.accuracyM!!))
        val stationary = speed != null && speed <= STATIONARY_SPEED_KMH
        val traveledM = if (!stationary && displacementM >= deadbandM) displacementM else 0.0
        if (stationary || traveledM > 0.0) distanceAnchor = sample
        val moving = speed?.let { it > STATIONARY_SPEED_KMH }
            ?: (directDistanceM >= deadbandM && directDistanceM / seconds * 3.6 > STATIONARY_SPEED_KMH)
        snapshot = snapshot.copy(
            distanceKm = snapshot.distanceKm + traveledM / 1000.0,
            distanceCoveredSeconds = snapshot.distanceCoveredSeconds + seconds,
            movingSeconds = snapshot.movingSeconds + if (moving) seconds else 0.0,
            stoppedSeconds = snapshot.stoppedSeconds + if (moving) 0.0 else seconds,
            maxSpeedKmh = max(snapshot.maxSpeedKmh, speed ?: 0.0),
        )
        updateElevation(sample, traveledM)
        return snapshot
    }

    private fun updateElevation(sample: GpsSample, traveledM: Double) {
        if (!sample.hasUsableHeight()) {
            resetElevation()
            return
        }
        val continuous = elevationReference == sample.altitudeReference
        if (!continuous) resetElevation()
        elevationReference = sample.altitudeReference
        if (continuous && traveledM == 0.0) return

        altitudeWindow.addLast(HeightFix(snapshot.distanceKm * 1000.0, sample.altitudeM!!, sample.verticalAccuracyM!!))
        if (altitudeWindow.size > 3) altitudeWindow.removeFirst()
        snapshot = snapshot.copy(
            elevationCoverageKm = snapshot.elevationCoverageKm + if (continuous) traveledM / 1000.0 else 0.0,
        )
        // A two-fix average turns one isolated startup spike into a fictitious hill.
        if (altitudeWindow.size < 3) {
            if (profile.isEmpty()) appendProfile(ElevationPoint(snapshot.distanceKm, sample.altitudeM))
            snapshot = snapshot.copy(slopeLabel = "Midiendo pendiente", profile = profile.toList())
            return
        }
        val filteredHeight = altitudeWindow.map { it.altitudeM }.sorted()[1]
        val height = HeightFix(snapshot.distanceKm * 1000.0, filteredHeight, altitudeWindow.maxOf { it.accuracyM })
        val anchor = ascentAnchor
        if (anchor == null) {
            ascentAnchor = height
        } else {
            val changeM = height.altitudeM - anchor.altitudeM
            if (abs(changeM) >= uncertaintyM(anchor, height)) {
                snapshot = snapshot.copy(
                    ascentM = snapshot.ascentM + max(0.0, changeM),
                    descentM = snapshot.descentM + max(0.0, -changeM),
                )
                ascentAnchor = height
            }
        }

        gradeWindow.addLast(height)
        while (gradeWindow.size > 2 && height.distanceM - gradeWindow.elementAt(1).distanceM >= MIN_GRADE_DISTANCE_M) {
            gradeWindow.removeFirst()
        }
        val start = gradeWindow.first()
        val gradeDistanceM = height.distanceM - start.distanceM
        val deltaM = height.altitudeM - start.altitudeM
        val grade = if (gradeDistanceM >= MIN_GRADE_DISTANCE_M && abs(deltaM) >= uncertaintyM(start, height)) {
            100.0 * deltaM / gradeDistanceM
        } else null

        appendProfile(ElevationPoint(snapshot.distanceKm, filteredHeight))
        snapshot = snapshot.copy(
            gradePercent = grade,
            slopeLabel = when {
                grade != null && grade > 0.0 -> "Subida"
                grade != null -> "Bajada"
                gradeDistanceM < MIN_GRADE_DISTANCE_M -> "Midiendo pendiente"
                else -> "Altitud imprecisa"
            },
            profile = profile.toList(),
        )
    }

    private fun resetElevation() {
        elevationReference = null
        altitudeWindow.clear()
        gradeWindow.clear()
        ascentAnchor = null
        profile.clear()
        profileSpacingM = 5.0
        snapshot = snapshot.copy(profile = emptyList(), gradePercent = null)
    }

    private fun appendProfile(point: ElevationPoint) {
        if (profile.isNotEmpty() && (point.distanceKm - profile.last().distanceKm) * 1000.0 < profileSpacingM) return
        if (profile.size >= MAX_PROFILE_POINTS) {
            val reduced = profile.filterIndexed { index, _ -> index % 2 == 0 }
            profile.clear()
            profile.addAll(reduced)
            profileSpacingM *= 2
        }
        profile.add(point)
    }

    private fun GpsSample.hasUsablePosition(): Boolean =
        latitude.isFinite() && latitude in -90.0..90.0 &&
            longitude.isFinite() && longitude in -180.0..180.0 &&
            accuracyM != null && accuracyM.isFinite() && accuracyM in 0.0..50.0

    private fun GpsSample.hasUsableHeight(): Boolean =
        altitudeM != null && altitudeM.isFinite() &&
            verticalAccuracyM != null && verticalAccuracyM.isFinite() && verticalAccuracyM in 0.0..10.0 &&
            altitudeReference in setOf("WGS84", "MSL")

    private fun GpsSample.usableSpeedKmh(): Double? = speedKmh?.takeIf {
        it.isFinite() && it in 0.0..(MAX_SPEED_MS * 3.6) &&
            speedAccuracyMs != null && speedAccuracyMs.isFinite() && speedAccuracyMs in 0.0..5.0
    }

    private fun uncertaintyM(a: HeightFix, b: HeightFix): Double = max(3.0, 2.0 * hypot(a.accuracyM, b.accuracyM))

    private fun distanceM(a: GpsSample, b: GpsSample): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val halfLat = sin((lat2 - lat1) / 2)
        val halfLon = sin(Math.toRadians(b.longitude - a.longitude) / 2)
        val haversine = halfLat * halfLat + cos(lat1) * cos(lat2) * halfLon * halfLon
        return 2 * EARTH_RADIUS_M * asin(sqrt(haversine.coerceIn(0.0, 1.0)))
    }

    private data class HeightFix(val distanceM: Double, val altitudeM: Double, val accuracyM: Double)

    private companion object {
        const val EARTH_RADIUS_M = 6_371_008.8
        const val MAX_GAP_SECONDS = 30.0
        const val MAX_SPEED_MS = 70.0
        const val STATIONARY_SPEED_KMH = 2.0
        const val MIN_GRADE_DISTANCE_M = 100.0
        const val MAX_PROFILE_POINTS = 512
    }
}
