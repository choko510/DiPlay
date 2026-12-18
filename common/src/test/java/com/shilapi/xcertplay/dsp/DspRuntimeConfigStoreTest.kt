package com.shilapi.xcertplay.dsp

import com.shilapi.xcertplay.media.dsp.DspDiagnosticsSnapshot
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
        assertTrue(store.studioLocalWarmEnabled())
        store.setStudioHotUpdatesEnabled(false)
        store.setStudioLocalWarmEnabled(false)

        assertFalse(store.studioHotUpdatesEnabled())
        assertFalse(store.studioLocalWarmEnabled())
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
    fun oldRendererCloseCannotClearTheNewRenderersSpeedTelemetry() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig(enabled = true))
        store.claimSpeedCompensationTelemetryOwner(100L)
        store.reportSpeedCompensationApplied(100L, 1L, 0.9, 0.9)
        store.claimSpeedCompensationTelemetryOwner(101L)
        store.reportSpeedCompensationApplied(101L, 2L, 0.8, 0.8)

        store.clearSpeedCompensationApplied(100L)
        assertEquals(2L, store.speedCompensationApplied()?.sequence)

        store.reportSpeedCompensationApplied(100L, 3L, 0.7, 0.7)
        assertEquals(2L, store.speedCompensationApplied()?.sequence)
        store.clearSpeedCompensationApplied(101L)
        assertNull(store.speedCompensationApplied())
    }

    @Test
    fun newRendererClaimsResetOldAppliedStateAndRejectOlderSequences() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig(enabled = true))
        store.claimSpeedCompensationTelemetryOwner(100L)
        store.reportSpeedCompensationApplied(100L, 9L, 0.9, 0.9)

        store.claimSpeedCompensationTelemetryOwner(101L)
        assertNull(store.speedCompensationApplied())

        store.reportSpeedCompensationApplied(101L, 9L, 0.8, 0.8)
        store.reportSpeedCompensationApplied(101L, 8L, 0.7, 0.7)
        val applied = requireNotNull(store.speedCompensationApplied())
        assertEquals(9L, applied.sequence)
        assertEquals(0.8, applied.currentLinearGain, 0.0)
    }

    @Test
    fun concurrentRendererClaimCloseAndReportNeverResurrectsAnOldOwner() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig(enabled = true))
        val start = CountDownLatch(1)
        val threads = (1..6).map { owner ->
            Thread {
                start.await()
                repeat(200) { index ->
                    if (index % 20 == 0) store.claimSpeedCompensationTelemetryOwner(owner.toLong())
                    store.reportSpeedCompensationApplied(
                        owner.toLong(),
                        (index + 1).toLong(),
                        0.9,
                        0.9,
                    )
                    if (index % 50 == 0) store.clearSpeedCompensationApplied(owner.toLong())
                }
            }
        }
        threads.forEach(Thread::start)
        start.countDown()
        threads.forEach { it.join(5_000) }
        threads.forEach { assertFalse(it.isAlive) }

        store.claimSpeedCompensationTelemetryOwner(999L)
        store.reportSpeedCompensationApplied(998L, 500L, 0.8, 0.8)
        assertNull(store.speedCompensationApplied())
        store.reportSpeedCompensationApplied(999L, 500L, 0.8, 0.8)
        assertEquals(500L, store.speedCompensationApplied()?.sequence)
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

    @Test
    fun clearSpeedCompensationAppliedRetriesUnderSeqlockContention() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig(enabled = true))
        store.claimSpeedCompensationTelemetryOwner(10L)
        store.reportSpeedCompensationApplied(10L, 1L, 0.75, 0.75)

        val keepWriting = java.util.concurrent.atomic.AtomicBoolean(true)
        val writerStarted = CountDownLatch(1)
        val writer = Thread {
            writerStarted.countDown()
            var seq = 2L
            while (keepWriting.get()) {
                store.reportSpeedCompensationApplied(10L, seq++, 0.75, 0.75)
            }
        }
        writer.start()
        assertTrue(writerStarted.await(5, TimeUnit.SECONDS))
        try {
            repeat(100) {
                store.clearSpeedCompensationApplied(10L)
            }
        } finally {
            keepWriting.set(false)
            writer.join(5_000)
        }
        store.clearSpeedCompensationApplied(10L)
        assertNull("clear must never be lost after contention", store.speedCompensationApplied())
    }

    @Test
    fun audioPathDiagnosticsRegistrationUnregistersWithoutClobberingNewerOwner() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig(enabled = true))
        val firstSnapshot = DspDiagnosticsSnapshot(available = true, audioPath = "DSP", ownerToken = 1L)
        val secondSnapshot = DspDiagnosticsSnapshot(available = true, audioPath = "DSP", ownerToken = 2L)

        val firstReg = store.registerAudioPathDiagnostics { firstSnapshot }
        assertEquals(firstSnapshot, store.audioPathDiagnostics())

        val secondReg = store.registerAudioPathDiagnostics { secondSnapshot }
        assertEquals(secondSnapshot, store.audioPathDiagnostics())

        // Closing the older registration must not clear the newer owner's source.
        firstReg.close()
        assertEquals(secondSnapshot, store.audioPathDiagnostics())

        // Closing the active registration releases the reference.
        secondReg.close()
        assertNull(store.audioPathDiagnostics())
    }

    @Test
    fun diagnosticSummaryIsFencedByOwnerAndGenerationAndClearsOnRelease() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        store.update(DspRuntimeConfig(enabled = true))
        store.claimRendererApplyStatusOwner(100L)
        store.reportDiagnosticSummary(100L, 1L, "role=MEDIA, notes=none")
        assertEquals("role=MEDIA, notes=none", store.diagnosticSummary())

        // Older generation and non-owner reports are ignored.
        store.reportDiagnosticSummary(100L, 0L, "stale-gen")
        store.reportDiagnosticSummary(99L, 5L, "stale-owner")
        assertEquals("role=MEDIA, notes=none", store.diagnosticSummary())

        // Claiming a new owner clears the prior owner's summary.
        store.claimRendererApplyStatusOwner(101L)
        assertEquals(null, store.diagnosticSummary())
        store.reportDiagnosticSummary(100L, 2L, "old-owner-after-transfer")
        assertEquals(null, store.diagnosticSummary())

        store.reportDiagnosticSummary(101L, 1L, "new-owner-active")
        assertEquals("new-owner-active", store.diagnosticSummary())

        // Releasing a non-owning renderer leaves the active owner summary intact; releasing the active owner clears it.
        store.clearDiagnosticSummary(100L)
        assertEquals("new-owner-active", store.diagnosticSummary())
        store.clearDiagnosticSummary(101L)
        assertEquals(null, store.diagnosticSummary())
    }

    @Test
    fun concurrentOwnerTransferPreventsStaleDiagnosticSummaryCasOverwrite() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        store.update(DspRuntimeConfig(enabled = true))
        store.claimRendererApplyStatusOwner(100L)

        val enteredCasWindow = CountDownLatch(1)
        val allowStaleCasResume = CountDownLatch(1)
        store.beforeDiagnosticSummaryCasForTesting = {
            store.beforeDiagnosticSummaryCasForTesting = null
            enteredCasWindow.countDown()
            check(allowStaleCasResume.await(5, TimeUnit.SECONDS))
        }

        val staleThread = Thread {
            store.reportDiagnosticSummary(100L, 1L, "stale-old-owner-summary")
        }.apply { isDaemon = true }
        staleThread.start()

        assertTrue(enteredCasWindow.await(5, TimeUnit.SECONDS))
        store.claimRendererApplyStatusOwner(101L)
        assertEquals(null, store.diagnosticSummary())

        allowStaleCasResume.countDown()
        staleThread.join(5_000)
        assertFalse(staleThread.isAlive)
        assertEquals(null, store.diagnosticSummary())

        store.reportDiagnosticSummary(101L, 1L, "new-owner-summary")
        assertEquals("new-owner-summary", store.diagnosticSummary())
    }

    @Test
    fun sameGenerationActiveDiagnosticSummaryCannotRollBackToPreparedUnderConcurrentCas() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        store.update(DspRuntimeConfig(enabled = true))
        store.claimRendererApplyStatusOwner(100L)

        val enteredPreparedCas = CountDownLatch(1)
        val allowPreparedResume = CountDownLatch(1)
        store.beforeDiagnosticSummaryCasForTesting = {
            store.beforeDiagnosticSummaryCasForTesting = null
            enteredPreparedCas.countDown()
            check(allowPreparedResume.await(5, TimeUnit.SECONDS))
        }

        val stalePreparedThread = Thread {
            store.reportDiagnosticSummary(100L, 1L, "gen=1, phase=PREPARED", DspRendererApplyPhase.PREPARED)
        }.apply { isDaemon = true }
        stalePreparedThread.start()

        assertTrue(enteredPreparedCas.await(5, TimeUnit.SECONDS))
        store.reportDiagnosticSummary(100L, 1L, "gen=1, phase=ACTIVE", DspRendererApplyPhase.ACTIVE)
        assertEquals("gen=1, phase=ACTIVE", store.diagnosticSummary())

        allowPreparedResume.countDown()
        stalePreparedThread.join(5_000)
        assertFalse(stalePreparedThread.isAlive)
        assertEquals("gen=1, phase=ACTIVE", store.diagnosticSummary())

        // Same-generation DEFERRED must also be rejected once ACTIVE is recorded.
        store.reportDiagnosticSummary(100L, 1L, "gen=1, phase=DEFERRED", DspRendererApplyPhase.DEFERRED)
        assertEquals("gen=1, phase=ACTIVE", store.diagnosticSummary())
    }

    @Test
    fun initialDiagnosticSummaryForOlderGenerationThanClaimSnapshotIsAccepted() {
        val store = DspRuntimeConfigStore(DspRuntimeConfig.disabled())
        store.update(DspRuntimeConfig(enabled = true))
        store.update(DspRuntimeConfig(enabled = true, gainDb = -3.0))
        assertEquals(2L, store.versionedSnapshot().generation)

        // Renderer claims ownership after config generation has already advanced to 2,
        // then publishes its initial active summary for generation 1.
        store.claimRendererApplyStatusOwner(100L)
        store.reportDiagnosticSummary(100L, 1L, "initial-gen1-active", DspRendererApplyPhase.ACTIVE)
        assertEquals("initial-gen1-active", store.diagnosticSummary())

        // Once generation 1 is recorded, older generations are rejected while newer generations advance.
        store.reportDiagnosticSummary(100L, 0L, "stale-gen0", DspRendererApplyPhase.ACTIVE)
        assertEquals("initial-gen1-active", store.diagnosticSummary())
        store.reportDiagnosticSummary(100L, 2L, "gen2-active", DspRendererApplyPhase.ACTIVE)
        assertEquals("gen2-active", store.diagnosticSummary())
    }
}
