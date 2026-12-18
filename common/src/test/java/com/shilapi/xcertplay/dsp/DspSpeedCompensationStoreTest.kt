package com.shilapi.xcertplay.dsp

import android.app.Application
import com.shilapi.xcertplay.speed.SpeedCompensationCurve
import com.shilapi.xcertplay.speed.SpeedCompensationPreset
import com.shilapi.xcertplay.speed.SpeedCompensationSettings
import com.shilapi.xcertplay.speed.SpeedCurvePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DspSpeedCompensationStoreTest {
    private val context: Application = RuntimeEnvironment.getApplication()

    @Test
    fun defaultsAreOffAndDoNotRequireAnyPermissionOrLocationData() {
        val store = DspSpeedCompensationStore(context)
        val settings = store.load()
        assertFalse(settings.masterEnabled)
        assertEquals(SpeedCompensationPreset.OFF, settings.preset)
        assertEquals(SpeedCompensationCurve.STANDARD, settings.customCurve)
        val preferences = context.getSharedPreferences("diplay_speed_compensation", 0)
        assertTrue(preferences.all.keys.none { key -> key.contains("latitude") || key.contains("longitude") })
    }

    @Test
    fun volumeOnlyCurveRoundTripsThroughPreferences() {
        val store = DspSpeedCompensationStore(context)
        val customCurve = SpeedCompensationCurve(
            listOf(
                SpeedCurvePoint(0.0, 0.0),
                SpeedCurvePoint(30.0, 0.4),
                SpeedCurvePoint(60.0, 1.2),
                SpeedCurvePoint(80.0, 1.8),
                SpeedCurvePoint(100.0, 2.5),
                SpeedCurvePoint(120.0, 3.2),
            ),
        )
        val settings = SpeedCompensationSettings(
            masterEnabled = true,
            preset = SpeedCompensationPreset.CUSTOM,
            customCurve = customCurve,
        )
        store.save(settings)
        assertEquals(settings, DspSpeedCompensationStore(context).load())
    }

    @Test
    fun corruptCurveFallsBackToTheStandardCurveWithoutThrowing() {
        val preferences = context.getSharedPreferences("diplay_speed_compensation", 0)
        preferences.edit()
            .putInt("schema_version", 1)
            .putString("preset", "CUSTOM")
            .putBoolean("master_enabled", true)
            .putBoolean("volume_enabled", true)
            .putBoolean("eq_enabled", true)
            .putInt("curve_point_count", 2)
            .putLong("curve_point_0_speed", 0L)
            .putLong("curve_point_0_volume", 0L)
            .putLong("curve_point_0_low", 123L)
            .putLong("curve_point_0_mid", 456L)
            .putLong("curve_point_0_high", 789L)
            // The second point is a duplicated 0 km/h origin, which the curve rejects.
            .putLong("curve_point_1_speed", 0L)
            .putLong("curve_point_1_volume", 0L)
            .putLong("curve_point_1_low", 123L)
            .putLong("curve_point_1_mid", 456L)
            .putLong("curve_point_1_high", 789L)
            .apply()

        val settings = DspSpeedCompensationStore(context).load()
        assertEquals(SpeedCompensationCurve.STANDARD, settings.customCurve)
        assertTrue(settings.masterEnabled)
        assertEquals(2, preferences.getInt("schema_version", 0))
        assertFalse(preferences.contains("curve_point_0_low"))
        assertFalse(preferences.contains("curve_point_0_mid"))
        assertFalse(preferences.contains("curve_point_0_high"))
        assertFalse(preferences.contains("volume_enabled"))
        assertFalse(preferences.contains("eq_enabled"))
    }

    @Test
    fun schemaOneMigrationDropsLegacyEqButKeepsTheVolumeCurve() {
        val preferences = context.getSharedPreferences("diplay_speed_compensation", 0)
        preferences.edit()
            .putInt("schema_version", 1)
            .putString("preset", "CUSTOM")
            .putBoolean("master_enabled", true)
            .putBoolean("volume_enabled", true)
            .putInt("curve_point_count", 2)
            .putLong("curve_point_0_speed", 0L)
            .putLong("curve_point_0_volume", 0L)
            .putLong("curve_point_0_low", 100L)
            .putLong("curve_point_0_mid", 200L)
            .putLong("curve_point_0_high", 300L)
            .putLong("curve_point_1_speed", 60.0.toRawBits())
            .putLong("curve_point_1_volume", 2.0.toRawBits())
            .putLong("curve_point_1_low", 100L)
            .putLong("curve_point_1_mid", 200L)
            .putLong("curve_point_1_high", 300L)
            .apply()

        val settings = DspSpeedCompensationStore(context).load()
        assertTrue(settings.masterEnabled)
        assertEquals(SpeedCompensationPreset.CUSTOM, settings.preset)
        assertEquals(2.0, settings.customCurve.volumeDbAt(120.0), 1e-9)
        assertEquals(2, preferences.getInt("schema_version", 0))
        assertFalse(preferences.contains("curve_point_1_low"))
        assertFalse(preferences.contains("volume_enabled"))
    }

    @Test
    fun unknownSchemaFallsBackToTheSafeDefaults() {
        val preferences = context.getSharedPreferences("diplay_speed_compensation", 0)
        preferences.edit()
            .putInt("schema_version", 999)
            .putString("preset", "STANDARD")
            .putBoolean("master_enabled", true)
            .apply()
        val settings = DspSpeedCompensationStore(context).load()
        assertFalse(settings.masterEnabled)
        assertEquals(SpeedCompensationPreset.OFF, settings.preset)
    }

    @Test
    fun wrongStoredTypesFallBackToTheSafeDefaults() {
        val preferences = context.getSharedPreferences("diplay_speed_compensation", 0)
        preferences.edit()
            .putString("master_enabled", "yes")
            .putString("volume_enabled", "yes")
            .putString("eq_enabled", "no")
            .putString("schema_version", "1")
            .apply()

        val settings = DspSpeedCompensationStore(context).load()
        assertEquals(SpeedCompensationSettings(), settings)
    }

    @Test
    fun resetReturnsToTheInitialOffState() {
        val store = DspSpeedCompensationStore(context)
        store.save(SpeedCompensationSettings(masterEnabled = true, preset = SpeedCompensationPreset.STRONG))
        store.reset()
        assertEquals(SpeedCompensationSettings(), store.load())
    }
}
