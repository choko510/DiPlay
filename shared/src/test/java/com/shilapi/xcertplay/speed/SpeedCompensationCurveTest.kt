package com.shilapi.xcertplay.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedCompensationCurveTest {
    @Test
    fun standardCurveMatchesTheDocumentedReleasePoints() {
        val curve = SpeedCompensationCurve.STANDARD
        val expected = listOf(0.0, 0.8, 2.0, 2.75, 3.5, 4.0)
        SpeedCompensationCurve.DEFAULT_SPEEDS_KMH.forEachIndexed { index, speed ->
            assertEquals(expected[index], curve.volumeDbAt(speed), 1e-9)
        }
        assertEquals(1.4, curve.volumeDbAt(45.0), 1e-9)
        assertEquals(2.375, curve.volumeDbAt(70.0), 1e-9)
        assertEquals(3.125, curve.volumeDbAt(90.0), 1e-9)
        assertEquals(3.75, curve.volumeDbAt(110.0), 1e-9)
    }

    @Test
    fun interpolationIsContinuousAndClampedOutsideTheCurve() {
        val curve = SpeedCompensationCurve.STANDARD
        assertEquals(3.5, curve.volumeDbAt(100.0), 1e-9)
        assertEquals(4.0, curve.volumeDbAt(120.0), 1e-9)
        assertEquals(4.0, curve.volumeDbAt(200.0), 1e-9)
        assertEquals(0.0, curve.volumeDbAt(-5.0), 1e-9)
        assertEquals(0.0, curve.volumeDbAt(Double.NaN), 1e-9)
        var previous = -1.0
        var speed = 0.0
        while (speed <= 120.0) {
            val value = curve.volumeDbAt(speed)
            assertTrue("curve must be monotonic at $speed km/h", value >= previous - 1e-12)
            assertTrue("curve must stay within the safety ceiling", value <= SpeedCurvePoint.MAX_VOLUME_DB)
            previous = value
            speed += 0.5
        }
    }

    @Test
    fun curveRejectsNonFiniteNegativeAndOutOfOrderPoints() {
        assertTrue(runCatching { SpeedCurvePoint(0.0, volumeDb = Double.NaN) }.isFailure)
        assertTrue(runCatching { SpeedCurvePoint(0.0, volumeDb = -0.1) }.isFailure)
        assertTrue(runCatching { SpeedCurvePoint(0.0, volumeDb = SpeedCurvePoint.MAX_VOLUME_DB + 0.1) }.isFailure)
        assertTrue(runCatching { SpeedCurvePoint(-1.0, volumeDb = 0.0) }.isFailure)
        assertTrue(runCatching { SpeedCurvePoint(Double.POSITIVE_INFINITY, volumeDb = 0.0) }.isFailure)
        assertTrue(
            runCatching {
                SpeedCompensationCurve(
                    listOf(
                        SpeedCurvePoint(0.0, 0.0),
                        SpeedCurvePoint(60.0, 0.0),
                        SpeedCurvePoint(30.0, 0.0),
                    ),
                )
            }.isFailure,
        )
        assertTrue(
            runCatching {
                SpeedCompensationCurve(
                    listOf(
                        SpeedCurvePoint(10.0, 0.0),
                        SpeedCurvePoint(30.0, 0.0),
                    ),
                )
            }.isFailure,
        )
        assertTrue(runCatching { SpeedCompensationCurve(emptyList()) }.isFailure)
    }

    @Test
    fun presetsScaleTheSameVolumeOnlyCurve() {
        assertEquals(0.0, SpeedCompensationSettings.ofPreset(SpeedCompensationPreset.OFF).curve.volumeDbAt(120.0), 1e-9)
        assertEquals(2.0, SpeedCompensationSettings.ofPreset(SpeedCompensationPreset.WEAK).curve.volumeDbAt(120.0), 1e-9)
        assertEquals(4.0, SpeedCompensationSettings.ofPreset(SpeedCompensationPreset.STANDARD).curve.volumeDbAt(120.0), 1e-9)
        val strong = SpeedCompensationSettings.ofPreset(SpeedCompensationPreset.STRONG)
        assertEquals(5.6, strong.curve.volumeDbAt(120.0), 1e-9)
        assertEquals(5.6, strong.maxCompensationDb, 1e-9)
        assertTrue(strong.curve.maxVolumeDb <= SpeedCurvePoint.MAX_VOLUME_DB)
        assertTrue(strong.curve.points.all { it.volumeDb >= 0.0 })
    }

    @Test
    fun customCurveEditsKeepPointsOrderedAndClampToNeighbours() {
        val curve = SpeedCompensationCurve.STANDARD
        val edited = curve.withPoint(1, speedKmh = 80.0, volumeDb = 9.0)
        assertEquals(80.0, edited.points[1].speedKmh, 1e-9)
        assertEquals(2.0, edited.points[1].volumeDb, 1e-9)
        // The following points are pushed forward to keep speeds strictly ordered.
        assertEquals(81.0, edited.points[2].speedKmh, 1e-9)
        assertEquals(82.0, edited.points[3].speedKmh, 1e-9)
        assertEquals(0.0, edited.points[0].speedKmh, 1e-9)

        val volume = curve.withVolume(2, 99.0)
        assertEquals(2.75, volume.points[2].volumeDb, 1e-9)
        assertEquals(curve.points.map { it.speedKmh }, volume.points.map { it.speedKmh })

        val settings = SpeedCompensationSettings().withCustomCurve(edited)
        assertEquals(SpeedCompensationPreset.CUSTOM, settings.preset)
    }

    @Test
    fun customCurvesAreNormalisedToSixMonotonicPoints() {
        val sparse = SpeedCompensationCurve(
            listOf(
                SpeedCurvePoint(0.0, 0.0),
                SpeedCurvePoint(50.0, 3.0),
                SpeedCurvePoint(120.0, 1.0),
            ),
        )
        val normalized = sparse.normalizedToDefaultSpeeds()
        assertEquals(SpeedCompensationCurve.DEFAULT_SPEEDS_KMH, normalized.points.map { it.speedKmh })
        assertEquals(1.8, normalized.points[1].volumeDb, 1e-9)
        assertEquals(3.0, normalized.points[2].volumeDb, 1e-9)
        assertEquals(3.0, normalized.points.last().volumeDb, 1e-9)
        assertTrue(normalized.points.zipWithNext().all { (a, b) -> b.volumeDb >= a.volumeDb })
    }

    @Test
    fun switchingPresetsKeepsTheCustomCurveForLaterEditing() {
        val custom = SpeedCompensationCurve.STANDARD.scaledBy(0.8)
        val settings = SpeedCompensationSettings(masterEnabled = true)
            .withCustomCurve(custom)
            .withPreset(SpeedCompensationPreset.STRONG)
        assertEquals(SpeedCompensationPreset.STRONG, settings.preset)
        assertEquals(custom, settings.customCurve)
        assertEquals(5.6, settings.curve.volumeDbAt(120.0), 1e-9)
        assertFalse(settings.curve.isNeutral)
    }
}