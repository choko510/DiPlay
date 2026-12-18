package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlayMediaHandler
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.IphoneUsbException
import com.shilapi.xcertplay.transport.LockdownPairingException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class CarPlayControllerWiredAttemptTest {
    @Test
    fun whileCurrentWiredAttemptReturnsWhetherBlockRan() {
        val statuses = CopyOnWriteArrayList<CarPlayStatus>()
        val controller = createController(statuses)
        try {
            activeAttempt(controller).set(10)
            var ran = 0
            assertTrue(controller.whileCurrentWiredAttempt(10) { ran++ })
            assertEquals(1, ran)

            assertFalse(controller.whileCurrentWiredAttempt(9) { ran++ })
            assertEquals(1, ran)
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    @Test
    fun confirmAndTransferCarkitClosesStreamAndCancelsWhenAttemptIsStale() {
        val statuses = CopyOnWriteArrayList<CarPlayStatus>()
        val controller = createController(statuses)
        val carkit = FakeDuplexStream(throwOnClose = true)
        var confirmCalled = false
        var openCsmCalled = false

        try {
            activeAttempt(controller).set(12)
            try {
                controller.confirmAndTransferCarkit(
                    startupAttempt = 11,
                    carkit = carkit,
                    confirmPersistence = { confirmCalled = true },
                    openCsm = {
                        openCsmCalled = true
                        error("openCsm must not run for a stale attempt")
                    },
                )
                fail("stale attempt must throw Cancelled")
            } catch (expected: LockdownPairingException.Cancelled) {
                // Close exception must not mask Cancelled.
                assertFalse(confirmCalled)
                assertFalse(openCsmCalled)
                assertEquals(1, carkit.closeCount.get())
                assertNull(csmField(controller).get(controller))
            }
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    @Test
    fun confirmAndTransferCarkitClosesStreamWhenOpenCsmThrows() {
        val statuses = CopyOnWriteArrayList<CarPlayStatus>()
        val controller = createController(statuses)
        val carkit = FakeDuplexStream()
        var confirmCalled = false

        try {
            activeAttempt(controller).set(20)
            try {
                controller.confirmAndTransferCarkit(
                    startupAttempt = 20,
                    carkit = carkit,
                    confirmPersistence = { confirmCalled = true },
                    openCsm = { throw IOException("iAP2 open failed") },
                )
                fail("openCsm exception must propagate")
            } catch (expected: IOException) {
                assertEquals("iAP2 open failed", expected.message)
                assertTrue(confirmCalled)
                assertEquals(1, carkit.closeCount.get())
                assertNull(csmField(controller).get(controller))
            }
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    @Test
    fun confirmAndTransferCarkitClosesCsmAndStreamWhenSupersededBeforePublish() {
        val statuses = CopyOnWriteArrayList<CarPlayStatus>()
        val controller = createController(statuses)
        val carkit = FakeDuplexStream()
        var openedSession: Iap2Session? = null

        try {
            activeAttempt(controller).set(30)
            try {
                controller.confirmAndTransferCarkit(
                    startupAttempt = 30,
                    carkit = carkit,
                    confirmPersistence = {},
                    openCsm = { stream ->
                        Iap2Session.open(stream, traceContext = "test").also {
                            openedSession = it
                            // Attempt is superseded while CSM is opening.
                            activeAttempt(controller).set(31)
                        }
                    },
                )
                fail("superseded attempt must throw Cancelled")
            } catch (expected: LockdownPairingException.Cancelled) {
                assertTrue(openedSession!!.isClosed)
                assertTrue(carkit.closeCount.get() >= 1)
                assertNull(csmField(controller).get(controller))
            }
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    @Test
    fun confirmAndTransferCarkitPublishesCsmWithoutClosingStreamWhenActive() {
        val statuses = CopyOnWriteArrayList<CarPlayStatus>()
        val controller = createController(statuses)
        val carkit = FakeDuplexStream()

        try {
            activeAttempt(controller).set(35)
            val published = controller.confirmAndTransferCarkit(
                startupAttempt = 35,
                carkit = carkit,
                confirmPersistence = {},
                openCsm = { stream -> Iap2Session.open(stream, traceContext = "test") },
            )
            assertSame(published, csmField(controller).get(controller))
            assertFalse(published.isClosed)
            assertEquals(0, carkit.closeCount.get())
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    @Test
    fun handleWiredBringUpFailureIgnoresCancelledAttempt() {
        val statuses = CopyOnWriteArrayList<CarPlayStatus>()
        val controller = createController(statuses)
        try {
            activeAttempt(controller).set(40)
            controller.handleWiredBringUpFailure(40, LockdownPairingException.Cancelled)

            assertEquals(0, transportFailureAttempt(controller).get())
            assertTrue(statuses.none { it is CarPlayStatus.Failed })
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    @Test
    fun handleWiredBringUpFailureIgnoresSupersededAttempt() {
        val statuses = CopyOnWriteArrayList<CarPlayStatus>()
        val controller = createController(statuses)
        try {
            activeAttempt(controller).set(42)
            controller.handleWiredBringUpFailure(
                startupAttempt = 41,
                error = IphoneUsbException.Protocol("late failure from previous attempt"),
            )

            assertEquals(0, transportFailureAttempt(controller).get())
            assertTrue(statuses.none { it is CarPlayStatus.Failed })
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    @Test
    fun handleWiredBringUpFailureMarksTransportFailureForActiveAttempt() {
        val statuses = CopyOnWriteArrayList<CarPlayStatus>()
        val controller = createController(statuses)
        try {
            activeAttempt(controller).set(50)
            controller.handleWiredBringUpFailure(
                startupAttempt = 50,
                error = IOException("USBMUX stream broken"),
            )

            assertEquals(50, transportFailureAttempt(controller).get())
        } finally {
            controller.close()
            assertTrue(controller.awaitClosed(2_000))
        }
    }

    private fun createController(statuses: MutableList<CarPlayStatus>): CarPlayController = CarPlayController(
        context = RuntimeEnvironment.getApplication(),
        config = CarPlayRuntimeConfig(
            mfiTarget = MfiTarget.LOCAL,
            transport = CarPlayTransport.WIRED,
            identification = Iap2IdentificationConfig(
                name = "test",
                modelIdentifier = "test",
                manufacturer = "test",
                serialNumber = "test",
                firmwareVersion = "1.0",
                hardwareVersion = "1.0",
                carPlayUsbInterfaceNumber = 0,
            ),
        ),
        airPlayConfig = AirPlayConfig(
            deviceName = "test",
            deviceId = "02:00:00:00:00:02",
            btMac = "02:00:00:00:00:01",
            sourceVersion = "1.0",
            main = AirPlayDisplayConfig(widthPixels = 800, heightPixels = 480),
        ),
        identity = AirPlayIdentity.generate(),
        pairings = PairingStore(),
        listener = object : AirPlaySessionListener {},
        media = object : AirPlayMediaHandler {},
        reportStatus = statuses::add,
    )

    private fun activeAttempt(controller: CarPlayController): AtomicInteger =
        controller.javaClass.getDeclaredField("activeWiredStartupAttempt")
            .apply { isAccessible = true }
            .get(controller) as AtomicInteger

    private fun transportFailureAttempt(controller: CarPlayController): AtomicInteger =
        controller.javaClass.getDeclaredField("wiredTransportFailureAttempt")
            .apply { isAccessible = true }
            .get(controller) as AtomicInteger

    private fun csmField(controller: CarPlayController) =
        controller.javaClass.getDeclaredField("csm").apply { isAccessible = true }

    private class FakeDuplexStream(
        private val throwOnClose: Boolean = false,
    ) : BlockingDuplexByteStream {
        private val closed = AtomicBoolean(false)
        val closeCount = AtomicInteger(0)

        override fun send(data: ByteArray) = Unit

        override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? {
            if (closed.get()) return null
            Thread.sleep(minOf(timeoutMillis.coerceAtLeast(1L), 10L))
            return null
        }

        override fun close() {
            closed.set(true)
            closeCount.incrementAndGet()
            if (throwOnClose) throw IOException("close failed")
        }
    }
}
