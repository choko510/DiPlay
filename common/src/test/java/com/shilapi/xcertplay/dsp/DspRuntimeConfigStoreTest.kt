package com.shilapi.xcertplay.dsp

import com.shilapi.xcertplay.media.dsp.DspRuntimeConfig
import com.shilapi.xcertplay.media.dsp.DspSpeedCompensationConfig
import com.shilapi.xcertplay.media.dsp.DspRendererApplyPhase
import com.shilapi.xcertplay.media.dsp.DspRendererApplyStatus
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DspRuntimeConfigStoreTest {
    @Test
    fun studioHotUpdateKillSwitchDoesNotChangeTheActiveAudioSnapshot() {
        val config = DspRuntimeConfig(enabled = true)
        val store = DspRuntimeConfigStore(config)

        assertTrue(store.studioHotUpdatesEnabled())
        assertFalse(store.studioLocalWarmEnabled())
        store.setStudioHotUpdatesEnabled(false)
        store.setStudioLocalWarmEnabled(true)

        assertFalse(store.studioHotUpdatesEnabled())
        assertTrue(store.studioLocalWarmEnabled())
        assertSame(config, store.snapshot())
    }

    @Test
    fun existingRendererSnapshotStaysStableWhileNewSnapshotsSeeTheUpdatedConfig() {
        val configA = DspRuntimeConfig(enabled = true, gainDb = -3.0)
        val configB = DspRuntimeConfig(enabled = true, gainDb = 6.0)
        val store = DspRuntimeConfigStore(configA)
        val existingRendererConfig = store.snapshot()

        store.update(configB)

        assertSame(configA, existingRendererConfig)
        assertSame(configB, store.snapshot())
        assertTrue(existingRendererConfig.gainDb == -3.0)
    }

    @Test
    fun speedCompensationIsTransientRuntimeStateAndSurvivesProfileUpdates() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig(enabled = true))
        val driving = DspSpeedCompensationConfig.fromAttenuationDb(1.5, sequence = 7L)
        store.updateSpeedCompensation(driving)
        assertEquals(driving, store.snapshot().speedCompensation)
        val generation = store.versionedSnapshot().generation

        // A profile/workspace update must keep the live speed layer instead of clearing it.
        store.update(DspRuntimeConfig(enabled = true, gainDb = -3.0))
        assertEquals(driving, store.snapshot().speedCompensation)
        assertEquals(-3.0, store.snapshot().gainDb, 0.0)
        assertTrue(store.versionedSnapshot().generation > generation)

        val generationBeforeSpeed = store.versionedSnapshot().generation
        store.updateSpeedCompensation(DspSpeedCompensationConfig.NEUTRAL)
        assertEquals(DspSpeedCompensationConfig.NEUTRAL, store.snapshot().speedCompensation)
        assertEquals(-3.0, store.snapshot().gainDb, 0.0)
        assertEquals(
            "speed is a control channel and must not invalidate the DSP pipeline generation",
            generationBeforeSpeed,
            store.versionedSnapshot().generation,
        )
    }

    @Test
    fun appliedSpeedTelemetryIsClearedWhenTheRendererCloses() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig(enabled = true))
        store.reportSpeedCompensationApplied(7L, 0.8, 0.6309573444801932)
        val applied = requireNotNull(store.speedCompensationApplied())
        assertEquals(7L, applied.sequence)

        store.clearSpeedCompensationApplied()

        assertNull(store.speedCompensationApplied())
    }

    @Test
    fun concurrentProfileAndSpeedUpdatesNeverPublishAStaleComposition() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig(enabled = true))
        val start = CountDownLatch(1)
        val done = CountDownLatch(2)
        val profiles = (1..200).map { index -> DspRuntimeConfig(enabled = true, gainDb = -0.01 * index) }
        val speeds = (1..200).map { index ->
            DspSpeedCompensationConfig.fromAttenuationDb(0.01 * index, sequence = index.toLong())
        }

        val profileThread = Thread {
            start.await()
            profiles.forEach(store::update)
            done.countDown()
        }
        val speedThread = Thread {
            start.await()
            speeds.forEach(store::updateSpeedCompensation)
            done.countDown()
        }
        profileThread.start()
        speedThread.start()
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS))
        profileThread.join()
        speedThread.join()

        val snapshot = store.snapshot()
        assertEquals("the last profile update must win", profiles.last().gainDb, snapshot.gainDb, 1.0e-9)
        assertEquals("the last speed update must win", speeds.last(), snapshot.speedCompensation)
    }

    @Test
    fun versionedSnapshotsAdvanceAndListenersCanBeRemoved() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig(enabled = false))
        val received = mutableListOf<Long>()
        val listener: Closeable = store.addListener { received += it.generation }

        store.update(DspRuntimeConfig(enabled = true))
        assertEquals(1L, store.versionedSnapshot().generation)
        listener.close()
        store.update(DspRuntimeConfig(enabled = false))

        assertEquals(listOf(0L, 1L), received)
        assertEquals(2L, store.versionedSnapshot().generation)
    }

    @Test
    fun rendererApplyStatusTracksProgressAndIgnoresStaleGenerations() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        store.update(DspRuntimeConfig(enabled = true))

        assertEquals(
            DspRendererApplyStatus(1L, DspRendererApplyPhase.REQUESTED),
            store.rendererApplyStatus(),
        )
        store.reportRendererApplyStatus(DspRendererApplyStatus(1L, DspRendererApplyPhase.PREPARING))
        store.reportRendererApplyStatus(DspRendererApplyStatus(1L, DspRendererApplyPhase.PREPARED))
        store.reportRendererApplyStatus(DspRendererApplyStatus(1L, DspRendererApplyPhase.DEFERRED, activeGeneration = 0L))
        store.update(DspRuntimeConfig(enabled = false))
        store.reportRendererApplyStatus(DspRendererApplyStatus(1L, DspRendererApplyPhase.ACTIVE, activeGeneration = 1L))

        assertEquals(
            DspRendererApplyStatus(2L, DspRendererApplyPhase.REQUESTED, activeGeneration = 0L),
            store.rendererApplyStatus(),
        )
    }

    @Test
    fun activeRendererStatusCannotRegressToPrepared() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        store.update(DspRuntimeConfig(enabled = true))
        store.reportRendererApplyStatus(DspRendererApplyStatus(1L, DspRendererApplyPhase.ACTIVE, activeGeneration = 1L))
        store.reportRendererApplyStatus(DspRendererApplyStatus(1L, DspRendererApplyPhase.PREPARED))

        assertEquals(
            DspRendererApplyStatus(1L, DspRendererApplyPhase.ACTIVE, activeGeneration = 1L),
            store.rendererApplyStatus(),
        )
    }

    @Test
    fun replacedRendererCannotOverwriteNewOwnerStatusForSameGeneration() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        store.update(DspRuntimeConfig(enabled = true))
        store.claimRendererApplyStatusOwner(100L)
        store.reportRendererApplyStatus(
            DspRendererApplyStatus(
                generation = 1L,
                phase = DspRendererApplyPhase.PREPARED,
                rendererOwnerToken = 100L,
            ),
        )

        store.claimRendererApplyStatusOwner(101L)
        store.reportRendererApplyStatus(
            DspRendererApplyStatus(
                generation = 1L,
                phase = DspRendererApplyPhase.ACTIVE,
                activeGeneration = 1L,
                rendererOwnerToken = 101L,
            ),
        )
        store.reportRendererApplyStatus(
            DspRendererApplyStatus(
                generation = 1L,
                phase = DspRendererApplyPhase.FAILED,
                activeGeneration = 0L,
                rendererOwnerToken = 100L,
            ),
        )

        assertEquals(
            DspRendererApplyStatus(
                generation = 1L,
                phase = DspRendererApplyPhase.ACTIVE,
                activeGeneration = 1L,
                rendererOwnerToken = 101L,
            ),
            store.rendererApplyStatus(),
        )
    }

    @Test
    fun delayedOlderRendererClaimCannotReplaceTheCurrentOwner() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        store.update(DspRuntimeConfig(enabled = true))
        store.claimRendererApplyStatusOwner(101L)
        store.reportRendererApplyStatus(
            DspRendererApplyStatus(
                generation = 1L,
                phase = DspRendererApplyPhase.ACTIVE,
                activeGeneration = 1L,
                rendererOwnerToken = 101L,
            ),
        )

        store.claimRendererApplyStatusOwner(100L)
        store.reportRendererApplyStatus(
            DspRendererApplyStatus(
                generation = 1L,
                phase = DspRendererApplyPhase.FAILED,
                rendererOwnerToken = 100L,
            ),
        )

        assertEquals(101L, store.rendererApplyStatus()?.rendererOwnerToken)
        assertEquals(DspRendererApplyPhase.ACTIVE, store.rendererApplyStatus()?.phase)
    }

    @Test
    fun concurrentRendererReplacementRejectsLateStatusFromThePreviousOwner() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        store.update(DspRuntimeConfig(enabled = true))
        store.claimRendererApplyStatusOwner(100L)
        val start = CountDownLatch(1)
        val oldOwner = Thread {
            check(start.await(5, TimeUnit.SECONDS))
            repeat(500) {
                store.reportRendererApplyStatus(
                    DspRendererApplyStatus(
                        generation = 1L,
                        phase = DspRendererApplyPhase.PREPARED,
                        rendererOwnerToken = 100L,
                    ),
                )
            }
        }
        val newOwner = Thread {
            check(start.await(5, TimeUnit.SECONDS))
            store.claimRendererApplyStatusOwner(101L)
            store.reportRendererApplyStatus(
                DspRendererApplyStatus(
                    generation = 1L,
                    phase = DspRendererApplyPhase.ACTIVE,
                    activeGeneration = 1L,
                    rendererOwnerToken = 101L,
                ),
            )
        }

        oldOwner.start()
        newOwner.start()
        start.countDown()
        oldOwner.join(5_000)
        newOwner.join(5_000)
        assertFalse(oldOwner.isAlive)
        assertFalse(newOwner.isAlive)
        store.reportRendererApplyStatus(
            DspRendererApplyStatus(
                generation = 1L,
                phase = DspRendererApplyPhase.FAILED,
                rendererOwnerToken = 100L,
            ),
        )

        assertEquals(101L, store.rendererApplyStatus()?.rendererOwnerToken)
        assertEquals(DspRendererApplyPhase.ACTIVE, store.rendererApplyStatus()?.phase)
    }

    @Test
    fun activePlaybackSampleRateTracksNewestRendererAndFallsBackWhenItReleases() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        val firstOwner = Any()
        val secondOwner = Any()

        assertEquals(null, store.activePlaybackSampleRateHz())
        store.reportPlaybackSampleRate(firstOwner, 44_100)
        store.reportPlaybackSampleRate(secondOwner, 48_000)
        assertEquals(48_000, store.activePlaybackSampleRateHz())

        store.reportPlaybackSampleRate(secondOwner, null)
        assertEquals(44_100, store.activePlaybackSampleRateHz())
        store.reportPlaybackSampleRate(firstOwner, 1_000)
        assertEquals(44_100, store.activePlaybackSampleRateHz())
        store.reportPlaybackSampleRate(firstOwner, null)
        assertEquals(null, store.activePlaybackSampleRateHz())
    }
}
