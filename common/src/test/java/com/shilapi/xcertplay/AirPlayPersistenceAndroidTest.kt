package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.media.NavigationAudioRoute
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AirPlayPersistenceAndroidTest {
    @Test
    fun navigationAudioRouteDefaultsToFullBandAndPersistsSelection() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        val hadSavedRoute = preferences.contains("navigation_audio_route")
        val savedRoute = preferences.getString("navigation_audio_route", null)

        try {
            preferences.edit().remove("navigation_audio_route").commit()
            assertEquals(NavigationAudioRoute.FULL_BAND, AirPlayPersistence.loadNavigationAudioRoute(context))

            AirPlayPersistence.saveNavigationAudioRoute(context, NavigationAudioRoute.SYSTEM_NAVIGATION)
            assertEquals(
                NavigationAudioRoute.SYSTEM_NAVIGATION,
                AirPlayPersistence.loadNavigationAudioRoute(context),
            )
        } finally {
            val editor = preferences.edit()
            if (hadSavedRoute) editor.putString("navigation_audio_route", savedRoute)
            else editor.remove("navigation_audio_route")
            editor.commit()
        }
    }

    @Test
    fun defaultsOemLabelToDiPlayAndPreservesSavedValue() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        val hadSavedLabel = preferences.contains("oem_label")
        val savedLabel = preferences.getString("oem_label", null)

        try {
            preferences.edit().remove("oem_label").commit()
            assertEquals("DiPlay", AirPlayPersistence.loadOemLabel(context))

            AirPlayPersistence.saveOemLabel(context, "Example OEM")
            assertEquals("Example OEM", AirPlayPersistence.loadOemLabel(context))
        } finally {
            val editor = preferences.edit()
            if (hadSavedLabel) editor.putString("oem_label", savedLabel)
            else editor.remove("oem_label")
            editor.commit()
        }
    }

    @Test
    fun iphoneUsbAutoLaunchDefaultsOffAndPersistsSelection() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        val hadSavedValue = preferences.contains("auto_launch_on_iphone_usb_attach")
        val savedValue = preferences.getBoolean("auto_launch_on_iphone_usb_attach", false)

        try {
            preferences.edit().remove("auto_launch_on_iphone_usb_attach").commit()
            assertEquals(false, AirPlayPersistence.loadAutoLaunchOnIphoneUsbAttach(context))

            assertEquals(true, AirPlayPersistence.saveAutoLaunchOnIphoneUsbAttach(context, true))
            assertEquals(true, AirPlayPersistence.loadAutoLaunchOnIphoneUsbAttach(context))
        } finally {
            val editor = preferences.edit()
            if (hadSavedValue) editor.putBoolean("auto_launch_on_iphone_usb_attach", savedValue)
            else editor.remove("auto_launch_on_iphone_usb_attach")
            editor.commit()
        }
    }

    @Test
    fun usePhoneMicrophoneDefaultsOffPersistsAndFormatsDiagnosticMode() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
        val hadSavedValue = preferences.contains("use_phone_microphone")
        val savedValue = preferences.getBoolean("use_phone_microphone", false)

        try {
            preferences.edit().remove("use_phone_microphone").commit()
            assertEquals(false, AirPlayPersistence.loadUsePhoneMicrophone(context))
            assertEquals("micMode=head_unit", AirPlayPersistence.diagnosticMicMode(false))

            AirPlayPersistence.saveUsePhoneMicrophone(context, true)
            assertEquals(true, AirPlayPersistence.loadUsePhoneMicrophone(context))
            assertEquals(
                "micMode=iphone_fallback (disabled by user)",
                AirPlayPersistence.diagnosticMicMode(true),
            )
        } finally {
            val editor = preferences.edit()
            if (hadSavedValue) editor.putBoolean("use_phone_microphone", savedValue)
            else editor.remove("use_phone_microphone")
            editor.commit()
        }
    }
}
