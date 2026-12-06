package com.shilapi.xcertplay.location

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidCarPlayLocationProviderTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun reset() = AndroidLocationHub.resetForTests()

    @After
    fun tearDown() = AndroidLocationHub.resetForTests()

    @Test
    fun trackingCallbackFollowsTheSubscriptionLifecycle() {
        val states = mutableListOf<Boolean>()
        val provider = AndroidCarPlayLocationProvider(
            context = context,
            onLocationTrackingChanged = { states += it },
        )

        assertTrue(provider.start())
        assertTrue("starting twice must not announce twice", provider.start())
        assertEquals(listOf(true), states)

        provider.stop()
        provider.stop()
        assertEquals(listOf(true, false), states)
    }
}
