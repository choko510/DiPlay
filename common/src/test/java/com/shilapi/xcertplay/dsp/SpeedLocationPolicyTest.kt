package com.shilapi.xcertplay.dsp

import android.Manifest
import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import com.shilapi.xcertplay.speed.SpeedCompensationPreset
import com.shilapi.xcertplay.speed.SpeedCompensationSettings
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpeedLocationPolicyTest {
    private val app: android.app.Application = RuntimeEnvironment.getApplication()
    private val context: Context = app

    @Before
    fun setUp() {
        DspSpeedCompensationStore(context).reset()
    }

    @After
    fun tearDown() {
        DspSpeedCompensationStore(context).reset()
    }

    @Test
    fun locationIsNotRequestedByDefault() {
        assertFalse(SpeedLocationPolicy.isRequested(context))
        assertFalse(SpeedLocationPolicy.canUse(context))
    }

    @Test
    fun locationRequiresTheSpeedFeatureDspAndFinePermission() {
        setDspEnabled(true)
        grantFineLocation()
        DspSpeedCompensationStore(context).save(
            SpeedCompensationSettings(masterEnabled = true, preset = SpeedCompensationPreset.STANDARD),
        )
        assertTrue(SpeedLocationPolicy.isRequested(context))
        assertTrue(SpeedLocationPolicy.canUse(context))

        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertTrue("the request is independent of the current permission", SpeedLocationPolicy.isRequested(context))
        assertFalse("without fine permission no location foreground type", SpeedLocationPolicy.canUse(context))
    }

    @Test
    fun locationIsNotRequestedWhenTheDspIsOff() {
        grantFineLocation()
        DspSpeedCompensationStore(context).save(
            SpeedCompensationSettings(masterEnabled = true, preset = SpeedCompensationPreset.STANDARD),
        )
        setDspEnabled(false)
        assertFalse(SpeedLocationPolicy.isRequested(context))
        assertFalse(SpeedLocationPolicy.canUse(context))
    }

    private fun setDspEnabled(enabled: Boolean) {
        context.getSharedPreferences("dsp_profile_selection", Context.MODE_PRIVATE)
            .edit().putBoolean("enabled", enabled).commit()
    }

    private fun grantFineLocation() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}