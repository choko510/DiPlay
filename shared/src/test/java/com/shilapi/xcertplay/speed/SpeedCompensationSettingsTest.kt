package com.shilapi.xcertplay.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedCompensationSettingsTest {
    @Test
    fun defaultsKeepTheFeatureOffAndNeutral() {
        val settings = SpeedCompensationSettings()

        assertFalse(settings.masterEnabled)
        assertFalse(settings.active)
        assertEquals(0.0, settings.maxCompensationDb, 1.0e-9)
        assertTrue(settings.curve.isNeutral)
    }

    @Test
    fun enablingWithoutAChosenPresetSelectsTheStandardCurve() {
        val enabled = SpeedCompensationSettings().withMasterEnabled(true)

        assertTrue(enabled.masterEnabled)
        assertEquals(SpeedCompensationPreset.STANDARD, enabled.preset)
        assertTrue(enabled.active)
        assertEquals(4.0, enabled.maxCompensationDb, 1.0e-9)
    }

    @Test
    fun enablingKeepsAnExplicitPreset() {
        val settings = SpeedCompensationSettings(preset = SpeedCompensationPreset.STRONG)

        assertEquals(SpeedCompensationPreset.STRONG, settings.withMasterEnabled(true).preset)
        assertEquals(5.6, settings.withMasterEnabled(true).maxCompensationDb, 1.0e-9)
    }

    @Test
    fun disablingKeepsThePresetForTheNextEnable() {
        val settings = SpeedCompensationSettings().withMasterEnabled(true)
        val disabled = settings.withMasterEnabled(false)

        assertFalse(disabled.masterEnabled)
        assertFalse(disabled.active)
        assertEquals(SpeedCompensationPreset.STANDARD, disabled.preset)
    }

    @Test
    fun theOffPresetCarriesANeutralCurveAndDisablesTheFeature() {
        val settings = SpeedCompensationSettings(masterEnabled = true)
            .withPreset(SpeedCompensationPreset.OFF)

        assertFalse(settings.masterEnabled)
        assertFalse(settings.active)
        assertEquals(0.0, settings.maxCompensationDb, 1.0e-9)
    }

    @Test
    fun customCurveDoesNotEnableTheFeatureByItself() {
        val settings = SpeedCompensationSettings().withCustomCurve(SpeedCompensationCurve.STANDARD)

        assertEquals(SpeedCompensationPreset.CUSTOM, settings.preset)
        assertFalse(settings.active)
        assertEquals(0.0, settings.maxCompensationDb, 1.0e-9)

        val enabled = settings.withMasterEnabled(true)
        assertTrue(enabled.active)
        assertEquals(4.0, enabled.maxCompensationDb, 1.0e-9)
    }

    @Test
    fun resetReturnsToTheDisabledDefault() {
        val settings = SpeedCompensationSettings.ofPreset(SpeedCompensationPreset.STRONG).resetToDefaults()
        assertEquals(SpeedCompensationSettings(), settings)
    }
}