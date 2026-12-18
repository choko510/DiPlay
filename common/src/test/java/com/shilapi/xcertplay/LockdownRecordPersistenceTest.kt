package com.shilapi.xcertplay

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.shilapi.xcertplay.transport.LockdownPairRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Each iPhone keeps its own wired pair record, so two drivers never make each other tap Trust again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class LockdownRecordPersistenceTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)

    @Before
    fun clearPreferences() {
        prefs.edit().clear().commit()
    }

    @Test
    fun eachIphoneLoadsOnlyItsOwnRecord() {
        save(record("a"))
        save(record("b"))
        assertEquals("HOST-a", load("a")?.hostId)
        assertEquals("HOST-b", load("b")?.hostId)
        assertNull(load("c"))
    }

    @Test
    fun clearingOneIphoneLeavesTheOther() {
        save(record("a"))
        save(record("b"))
        AirPlayPersistence.clearLockdownRecord(context, deviceKey("a"))
        assertNull(load("a"))
        assertEquals("HOST-b", load("b")?.hostId)
        assertEquals("host-private-b", String(load("b")!!.hostPrivateKeyPem))
    }

    @Test
    fun clearingAnUnknownIphoneChangesNothing() {
        save(record("a"))
        AirPlayPersistence.clearLockdownRecord(context, deviceKey("never-paired"))
        assertEquals("HOST-a", load("a")?.hostId)
        assertEquals(1, ids().size)
    }

    @Test
    fun clearingAnIphoneRemovesOnlyItsOwnFieldValues() {
        save(record("a"))
        save(record("b"))
        AirPlayPersistence.clearLockdownRecord(context, deviceKey("b"))
        val staleFields = prefs.all.keys.filter { it.startsWith("lockdown.") && it.endsWith(".host_private") }
        assertEquals(1, staleFields.size)
        assertEquals("host-private-a".toByteArray().toHex(), prefs.getString(staleFields.single(), null))
    }

    @Test
    fun savingAnIphoneAgainReplacesItsRecord() {
        save(record("a", hostId = "FIRST"))
        save(record("a", hostId = "SECOND"))
        assertEquals("SECOND", load("a")?.hostId)
        assertTrue(prefs.all.values.none { it == "FIRST" })
    }

    @Test
    fun savingTheSameIphoneTwiceCountsOnce() {
        save(record("a", hostId = "FIRST"))
        save(record("a", hostId = "SECOND"))
        for (phone in 1..7) save(record("p$phone"))
        assertEquals("SECOND", load("a")?.hostId)
        assertEquals(8, ids().size)
        assertNotNull(load("p7"))
    }

    @Test
    fun legacySingleRecordKeepsLoadingForItsIphone() {
        writeLegacy(record("a"))
        assertEquals("HOST-a", load("a")?.hostId)
        assertNull(load("b"))
        assertTrue(LEGACY_KEYS.none(prefs::contains))
        assertEquals("HOST-a", load("a")?.hostId)
    }

    @Test
    fun legacySingleRecordSurvivesAnotherIphonePairing() {
        writeLegacy(record("a"))
        save(record("b"))
        assertEquals("HOST-a", load("a")?.hostId)
        assertEquals("HOST-b", load("b")?.hostId)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
    }

    @Test
    fun migratingTwiceLeavesOneRecordForTheLegacyIphone() {
        writeLegacy(record("a"))
        assertEquals("HOST-a", load("a")?.hostId)
        // A second run sees the converted store; the legacy keys are already gone.
        save(record("a", hostId = "RENEWED"))
        assertEquals("RENEWED", load("a")?.hostId)
        assertEquals(1, ids().size)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
    }

    @Test
    fun anInterruptedMigrationRepeatsWithoutLosingTheRecord() {
        // State after a crash between saving the per-iPhone record and removing the flat keys:
        // both copies hold the same record.
        writeLegacy(record("a"))
        assertEquals("HOST-a", load("a")?.hostId)
        writeLegacy(record("a", hostId = "HOST-a"))
        assertEquals("HOST-a", load("a")?.hostId)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
        assertEquals(1, ids().size)
    }

    @Test
    fun aDifferingPerIphoneCopyKeepsTheLegacyRecordUntilAConnectionConfirmsIt() {
        writeLegacy(record("a"))
        // The stored copy is A's, but carries a HostID the older build never saved.
        writeStored(record("a", hostId = "WRONG-HOST"))

        assertEquals("WRONG-HOST", load("a")?.hostId)
        // Repeated reads never overwrite the stored copy with the older one, which is kept aside
        // rather than offered as the active record.
        assertEquals("WRONG-HOST", load("a")?.hostId)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
        assertTrue(RETAINED_KEYS.all(prefs::contains))
        assertEquals("HOST-a", prefs.getString("lockdown_retained.host_id", null))
        assertEquals("HOST-a", AirPlayPersistence.loadLegacyLockdownRecord(context, deviceKey("a"))?.hostId)

        // A connection that worked with the stored record makes the retained copy obsolete.
        AirPlayPersistence.markLockdownRecordUsed(context, deviceKey("a"))
        assertEquals("WRONG-HOST", load("a")?.hostId)
        assertTrue(RETAINED_KEYS.none(prefs::contains))
    }

    @Test
    fun aDifferingStoredKeyMaterialKeepsTheLegacyRecord() {
        writeLegacy(record("a"))
        writeStored(record("a", hostPrivateKey = "truncated"))

        assertEquals("truncated", String(load("a")!!.hostPrivateKeyPem))
        assertEquals(
            "host-private-a".toByteArray().toHex(),
            prefs.getString("lockdown_retained.host_private", null),
        )
        assertTrue(RETAINED_KEYS.all(prefs::contains))
    }

    @Test
    fun theRetainedLegacyRecordIsOfferedOnlyForItsOwnIphone() {
        writeLegacy(record("a"))
        writeStored(record("a", hostId = "WRONG-HOST"))

        assertEquals("HOST-a", AirPlayPersistence.loadLegacyLockdownRecord(context, deviceKey("a"))?.hostId)
        assertNull(AirPlayPersistence.loadLegacyLockdownRecord(context, deviceKey("b")))
    }

    @Test
    fun promotingTheRetainedRecordRestoresTheIphoneWithoutANewPair() {
        writeLegacy(record("a"))
        writeStored(record("a", hostId = "WRONG-HOST"))
        // The stored copy is rejected, so it is cleared exactly as the controller does.
        AirPlayPersistence.clearLockdownRecord(context, deviceKey("a"))
        assertNull(load("a"))

        val retained = AirPlayPersistence.loadLegacyLockdownRecord(context, deviceKey("a"))!!
        assertTrue(AirPlayPersistence.promoteLegacyLockdownRecord(context, retained))

        assertEquals("HOST-a", load("a")?.hostId)
        assertEquals("host-private-a", String(load("a")!!.hostPrivateKeyPem))
        assertEquals(listOf(id("a")), ids())
        assertTrue(LEGACY_KEYS.none(prefs::contains))
        assertTrue(RETAINED_KEYS.none(prefs::contains))
    }

    @Test
    fun promotingTheSameRetainedRecordTwiceIsStable() {
        writeLegacy(record("a"))
        writeStored(record("a", hostId = "WRONG-HOST"))
        AirPlayPersistence.clearLockdownRecord(context, deviceKey("a"))
        val retained = AirPlayPersistence.loadLegacyLockdownRecord(context, deviceKey("a"))!!

        assertTrue(AirPlayPersistence.promoteLegacyLockdownRecord(context, retained))
        assertTrue(AirPlayPersistence.promoteLegacyLockdownRecord(context, retained))

        assertEquals("HOST-a", load("a")?.hostId)
        assertEquals(1, ids().size)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
    }

    @Test
    fun promotingARetainedRecordKeepsOtherIphonesRecords() {
        writeStored(record("b"))
        writeLegacy(record("a"))
        writeStored(record("a", hostId = "WRONG-HOST"))
        AirPlayPersistence.clearLockdownRecord(context, deviceKey("a"))

        val retained = AirPlayPersistence.loadLegacyLockdownRecord(context, deviceKey("a"))!!
        assertTrue(AirPlayPersistence.promoteLegacyLockdownRecord(context, retained))

        assertEquals("HOST-a", load("a")?.hostId)
        assertEquals("HOST-b", load("b")?.hostId)
        assertEquals("host-private-b", String(load("b")!!.hostPrivateKeyPem))
    }

    @Test
    fun aNewPairingStillWorksWhenBothSavedCopiesWereRejected() {
        writeLegacy(record("a"))
        writeStored(record("a", hostId = "WRONG-HOST"))
        AirPlayPersistence.clearLockdownRecord(context, deviceKey("a"))

        // The retained record was rejected too, so the controller pairs a new record and keeps it.
        save(record("a", hostId = "HOST-NEW"))

        assertEquals("HOST-NEW", load("a")?.hostId)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
        assertEquals(listOf(id("a")), ids())
        // The rejected copy stays aside until a connection confirms the new record.
        assertTrue(RETAINED_KEYS.all(prefs::contains))
        AirPlayPersistence.markLockdownRecordUsed(context, deviceKey("a"))
        assertTrue(RETAINED_KEYS.none(prefs::contains))
    }

    @Test
    fun aWrongTypeInTheIdListIsIgnoredInsteadOfThrowing() {
        save(record("a"))
        prefs.edit().putInt("lockdown_record_ids", 7).commit()

        assertNull(load("a"))
        assertNull(AirPlayPersistence.loadNewestLockdownRecord(context))
        assertNull(AirPlayPersistence.loadNewestLockdownRecord(context))

        // Recovery: pairing the iPhone again rebuilds the list.
        save(record("a"))
        assertEquals(listOf(id("a")), ids())
        assertEquals("HOST-a", load("a")?.hostId)
    }

    @Test
    fun incompleteLegacyRecordIsDroppedWithoutLoading() {
        prefs.edit().putString("lockdown_host_id", "HOST-a").putString("lockdown_wifi_mac", "aa:bb").commit()
        save(record("b"))
        assertNull(load("a"))
        assertEquals("HOST-b", load("b")?.hostId)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
    }

    @Test
    fun undecodableLegacyRecordIsDropped() {
        prefs.edit()
            .putString("lockdown_host_id", "HOST-a")
            .putString("lockdown_system_buid", "BUID-a")
            .putString("lockdown_wifi_mac", "aa:bb:cc:dd:ee:ff")
            .putString("lockdown_device_public", "not-hex")
            .putString("lockdown_device_cert", "00")
            .putString("lockdown_host_private", "00")
            .putString("lockdown_host_cert", "00")
            .putString("lockdown_root_private", "00")
            .putString("lockdown_root_cert", "00")
            .commit()
        assertNull(load("a"))
        assertTrue(LEGACY_KEYS.none(prefs::contains))
    }

    @Test
    fun ninthIphoneEvictsTheLeastRecentlySaved() {
        for (phone in 1..8) save(record("p$phone"))
        save(record("p1"))
        save(record("p9"))
        assertNull(load("p2"))
        assertTrue(prefs.all.values.none { it == "HOST-p2" })
        for (phone in listOf(1, 3, 4, 5, 6, 7, 8, 9)) assertNotNull("p$phone", load("p$phone"))
    }

    @Test
    fun aConfirmedConnectionMovesItsRecordToTheFrontWithoutRenewingIt() {
        for (phone in 1..8) save(record("p$phone"))
        val before = load("p1")!!
        AirPlayPersistence.markLockdownRecordUsed(context, deviceKey("p1"))
        save(record("p9"))
        assertNotNull(load("p1"))
        assertNull(load("p2"))
        assertEquals(before.hostId, load("p1")?.hostId)
        assertEquals(String(before.hostPrivateKeyPem), String(load("p1")!!.hostPrivateKeyPem))
    }

    @Test
    fun markingAnUnknownIphoneChangesNothing() {
        save(record("a"))
        AirPlayPersistence.markLockdownRecordUsed(context, deviceKey("never-paired"))
        assertEquals(listOf(id("a")), ids())
    }

    @Test
    fun theNewestRecordIsTheLastOneUsed() {
        assertNull(AirPlayPersistence.loadNewestLockdownRecord(context))
        save(record("a"))
        save(record("b"))
        assertEquals("HOST-b", AirPlayPersistence.loadNewestLockdownRecord(context)?.hostId)
        AirPlayPersistence.markLockdownRecordUsed(context, deviceKey("a"))
        assertEquals("HOST-a", AirPlayPersistence.loadNewestLockdownRecord(context)?.hostId)
        save(record("a"))
        assertEquals("HOST-a", AirPlayPersistence.loadNewestLockdownRecord(context)?.hostId)
    }

    @Test
    fun aLegacyRecordIsTheNewest() {
        writeLegacy(record("a"))
        assertEquals("HOST-a", AirPlayPersistence.loadNewestLockdownRecord(context)?.hostId)
    }

    @Test
    fun aCorruptRecordIsSkippedAndDoesNotBlockAnotherIphone() {
        save(record("a"))
        save(record("b"))
        prefs.edit().putString("lockdown.${id("b")}.device_cert", "not-hex").commit()
        assertNull(load("b"))
        assertEquals("HOST-a", load("a")?.hostId)
        // A corrupt newest entry is skipped for the fallback port too.
        assertEquals("HOST-a", AirPlayPersistence.loadNewestLockdownRecord(context)?.hostId)
    }

    @Test
    fun invalidAndDuplicatedIdsInTheStoredListAreIgnored() {
        save(record("a"))
        val stored = "${id("a")},not-a-fingerprint,../escape,${id("a")}"
        prefs.edit().putString("lockdown_record_ids", stored).commit()
        assertEquals("HOST-a", load("a")?.hostId)
        save(record("b"))
        assertEquals(listOf(id("b"), id("a")), ids())
        assertTrue(prefs.getString("lockdown.not-a-fingerprint.host_id", null) == null)
    }

    @Test
    fun anOrphanRecordWithoutAListEntryIsNotOffered() {
        save(record("a"))
        prefs.edit().remove("lockdown_record_ids").commit()
        assertNull(load("a"))
        assertNull(AirPlayPersistence.loadNewestLockdownRecord(context))
        // The bytes stay until the same iPhone pairs again; nothing unrelated is removed.
        assertTrue(prefs.contains("lockdown.${id("a")}.host_id"))
    }

    @Test
    fun concurrentSaveAndClearKeepTheListConsistent() {
        save(record("a"))
        val executor = Executors.newFixedThreadPool(4)
        val failures = try {
            (1..4).map { worker ->
                executor.submit {
                    for (round in 1..10) {
                        val phone = "w$worker-$round"
                        save(record(phone))
                        AirPlayPersistence.markLockdownRecordUsed(context, deviceKey(phone))
                        if (round % 3 == 0) AirPlayPersistence.clearLockdownRecord(context, deviceKey(phone))
                    }
                }
            }.map { future ->
                // A worker that throws or hangs must fail this test instead of passing unnoticed.
                runCatching { future.get(60, TimeUnit.SECONDS) }.exceptionOrNull()
            }
        } finally {
            executor.shutdownNow()
        }
        assertEquals(emptyList<Throwable>(), failures.filterNotNull())

        val ids = ids()
        assertTrue("at most $ids", ids.size <= 8)
        assertEquals(ids.distinct(), ids)
        // Every listed id names a record that loads for the key stored under it, and that key is the
        // one the id was derived from.
        for (recordId in ids) {
            val publicKey = prefs.getString("lockdown.$recordId.device_public", null)!!.decodeHex()
            assertEquals(recordId, sha256Hex(publicKey))
            assertNotNull("$recordId does not load", AirPlayPersistence.loadLockdownRecord(context, publicKey))
        }
        for (phone in listOf("a")) {
            if (id(phone) in ids) assertEquals("HOST-$phone", load(phone)?.hostId)
        }
    }

    @Test
    fun aDamagedPerIphoneCopyIsRestoredFromTheLegacyRecord() {
        writeLegacy(record("a"))
        // A migration that recorded the id but left a copy that no longer restores.
        prefs.edit()
            .putString("lockdown.${id("a")}.host_id", "DAMAGED")
            .putString("lockdown.${id("a")}.system_buid", "BUID-a")
            .putString("lockdown.${id("a")}.wifi_mac", "aa:bb:cc:dd:ee:ff")
            .putString("lockdown.${id("a")}.device_public", deviceKey("a").toHex())
            .putString("lockdown.${id("a")}.device_cert", "zz")
            .putString("lockdown.${id("a")}.host_private", "00")
            .putString("lockdown.${id("a")}.host_cert", "00")
            .putString("lockdown.${id("a")}.root_private", "00")
            .putString("lockdown.${id("a")}.root_cert", "00")
            .putString("lockdown_record_ids", id("a"))
            .commit()

        assertEquals("HOST-a", load("a")?.hostId)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
        assertEquals("host-private-a", String(load("a")!!.hostPrivateKeyPem))
    }

    @Test
    fun aPerIphoneCopyWhoseFingerprintIsWrongIsRestoredFromTheLegacyRecord() {
        writeLegacy(record("a"))
        // The copy under A's id carries B's public key, so it is not A's record.
        prefs.edit()
            .putString("lockdown.${id("a")}.host_id", "HOST-b")
            .putString("lockdown.${id("a")}.system_buid", "BUID-b")
            .putString("lockdown.${id("a")}.wifi_mac", "aa:bb:cc:dd:ee:ff")
            .putString("lockdown.${id("a")}.device_public", deviceKey("b").toHex())
            .putString("lockdown.${id("a")}.device_cert", "device-cert-b".toByteArray().toHex())
            .putString("lockdown.${id("a")}.host_private", "host-private-b".toByteArray().toHex())
            .putString("lockdown.${id("a")}.host_cert", "host-cert-b".toByteArray().toHex())
            .putString("lockdown.${id("a")}.root_private", "root-private-b".toByteArray().toHex())
            .putString("lockdown.${id("a")}.root_cert", "root-cert-b".toByteArray().toHex())
            .putString("lockdown_record_ids", id("a"))
            .commit()

        assertEquals("HOST-a", load("a")?.hostId)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
    }

    @Test
    fun aRecordWhoseDeviceKeyDoesNotMatchItsIdIsNotUsed() {
        save(record("a"))
        prefs.edit()
            .putString("lockdown.${id("a")}.device_public", deviceKey("b").toHex())
            .commit()
        assertNull(load("a"))
        assertNull(AirPlayPersistence.loadNewestLockdownRecord(context))
        // Booking another iPhone drops the unusable id instead of keeping it in the rotation.
        save(record("c"))
        assertEquals(listOf(id("c")), ids())
        assertTrue(prefs.contains("lockdown.${id("a")}.host_id"))
    }

    @Test
    fun aValueStoredWithAnUnexpectedTypeIsIgnored() {
        save(record("a"))
        save(record("b"))
        prefs.edit().putInt("lockdown.${id("b")}.host_id", 7).commit()
        assertNull(load("b"))
        assertEquals("HOST-a", load("a")?.hostId)
        assertEquals("HOST-a", AirPlayPersistence.loadNewestLockdownRecord(context)?.hostId)
    }

    @Test
    fun noPrivateMaterialIsStoredOutsideTheLockdownRecordKeys() {
        save(record("a"))
        val secret = prefs.all.filterValues { it == "host-private-a".toByteArray().toHex() }.keys
        assertEquals(setOf("lockdown.${id("a")}.host_private"), secret)
        assertTrue(LEGACY_KEYS.none(prefs::contains))
    }

    @Test
    fun promoteLegacyLockdownRecordCommitsAtomicallyInOneEdit() {
        val fakePrefs = RecordingSharedPreferences()
        val fakeContext = contextWithPrefs(fakePrefs)
        val retained = record("a")
        writeRetainedTo(fakePrefs, retained)
        fakePrefs.resetCounters()

        assertTrue(AirPlayPersistence.promoteLegacyLockdownRecord(fakeContext, retained))

        assertEquals(1, fakePrefs.commitCount)
        assertEquals(0, fakePrefs.applyCount)
        assertTrue(RETAINED_KEYS.none(fakePrefs::contains))
        assertEquals(id("a"), fakePrefs.getString("lockdown_record_ids", null))
        assertEquals("HOST-a", AirPlayPersistence.loadLockdownRecord(fakeContext, deviceKey("a"))?.hostId)
    }

    @Test
    fun promoteLegacyLockdownRecordReturnsFalseAndKeepsRetainedRecordWhenCommitFails() {
        val fakePrefs = RecordingSharedPreferences(commitSucceeds = false)
        val fakeContext = contextWithPrefs(fakePrefs)
        val retained = record("a")
        writeRetainedTo(fakePrefs, retained)
        fakePrefs.resetCounters()

        assertFalse(AirPlayPersistence.promoteLegacyLockdownRecord(fakeContext, retained))

        assertEquals(1, fakePrefs.commitCount)
        assertEquals(0, fakePrefs.applyCount)
        assertTrue(RETAINED_KEYS.all(fakePrefs::contains))
        assertNull(fakePrefs.getString("lockdown_record_ids", null))
    }

    @Test
    fun retainingLegacyRecordEvictsNinthRecordFieldKeys() {
        // Store 8 iPhones (p1..p8), plus an unlisted differing stored copy for "a" and a legacy copy for "a".
        for (phone in 1..8) save(record("p$phone"))
        val aId = id("a")
        val aWrong = record("a", hostId = "WRONG-HOST")
        prefs.edit()
            .putString("lockdown.$aId.host_id", aWrong.hostId)
            .putString("lockdown.$aId.system_buid", aWrong.systemBuid)
            .putString("lockdown.$aId.wifi_mac", aWrong.wifiMacAddress)
            .putString("lockdown.$aId.device_public", aWrong.devicePublicKeyPem.toHex())
            .putString("lockdown.$aId.device_cert", aWrong.deviceCertificatePem.toHex())
            .putString("lockdown.$aId.host_private", aWrong.hostPrivateKeyPem.toHex())
            .putString("lockdown.$aId.host_cert", aWrong.hostCertificatePem.toHex())
            .putString("lockdown.$aId.root_private", aWrong.rootPrivateKeyPem.toHex())
            .putString("lockdown.$aId.root_cert", aWrong.rootCertificatePem.toHex())
            .commit()
        writeLegacy(record("a"))

        // Trigger migration: "a" is prepended to the 8-element list, evicting p1 (least recent).
        assertEquals("WRONG-HOST", load("a")?.hostId)
        assertEquals(8, ids().size)
        assertNull(load("p1"))
        val evictedPrefix = "lockdown.${id("p1")}."
        assertTrue(prefs.all.keys.none { it.startsWith(evictedPrefix) })
        assertTrue(RETAINED_KEYS.all(prefs::contains))
    }

    @Test
    fun migratingMatchingLegacyRecordEvictsNinthRecordFieldKeys() {
        for (phone in 1..8) save(record("p$phone"))
        val aRecord = record("a")
        val aId = id("a")
        prefs.edit()
            .putString("lockdown.$aId.host_id", aRecord.hostId)
            .putString("lockdown.$aId.system_buid", aRecord.systemBuid)
            .putString("lockdown.$aId.wifi_mac", aRecord.wifiMacAddress)
            .putString("lockdown.$aId.device_public", aRecord.devicePublicKeyPem.toHex())
            .putString("lockdown.$aId.device_cert", aRecord.deviceCertificatePem.toHex())
            .putString("lockdown.$aId.host_private", aRecord.hostPrivateKeyPem.toHex())
            .putString("lockdown.$aId.host_cert", aRecord.hostCertificatePem.toHex())
            .putString("lockdown.$aId.root_private", aRecord.rootPrivateKeyPem.toHex())
            .putString("lockdown.$aId.root_cert", aRecord.rootCertificatePem.toHex())
            .commit()
        writeLegacy(aRecord)

        assertEquals("HOST-a", load("a")?.hostId)
        assertEquals(8, ids().size)
        assertNull(load("p1"))
        val evictedPrefix = "lockdown.${id("p1")}."
        assertTrue(prefs.all.keys.none { it.startsWith(evictedPrefix) })
        assertTrue(LEGACY_KEYS.none(prefs::contains))
    }

    private fun contextWithPrefs(fakePrefs: SharedPreferences): Context = object : ContextWrapper(context) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = fakePrefs
    }

    private fun writeRetainedTo(target: RecordingSharedPreferences, record: LockdownPairRecord) {
        target.seed(
            mapOf(
                "lockdown_retained.host_id" to record.hostId,
                "lockdown_retained.system_buid" to record.systemBuid,
                "lockdown_retained.wifi_mac" to record.wifiMacAddress,
                "lockdown_retained.device_public" to record.devicePublicKeyPem.toHex(),
                "lockdown_retained.device_cert" to record.deviceCertificatePem.toHex(),
                "lockdown_retained.host_private" to record.hostPrivateKeyPem.toHex(),
                "lockdown_retained.host_cert" to record.hostCertificatePem.toHex(),
                "lockdown_retained.root_private" to record.rootPrivateKeyPem.toHex(),
                "lockdown_retained.root_cert" to record.rootCertificatePem.toHex(),
            ),
        )
    }

    private class RecordingSharedPreferences(
        var commitSucceeds: Boolean = true,
    ) : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()
        var commitCount = 0
            private set
        var applyCount = 0
            private set

        fun seed(entries: Map<String, Any?>) {
            data.putAll(entries)
        }

        fun resetCounters() {
            commitCount = 0
            applyCount = 0
        }

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            if (key != null && data.containsKey(key)) data[key] as String? else defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            if (key != null && data.containsKey(key)) data[key] as MutableSet<String>? else defValues
        override fun getInt(key: String?, defValue: Int): Int =
            if (key != null && data.containsKey(key)) data[key] as Int else defValue
        override fun getLong(key: String?, defValue: Long): Long =
            if (key != null && data.containsKey(key)) data[key] as Long else defValue
        override fun getFloat(key: String?, defValue: Float): Float =
            if (key != null && data.containsKey(key)) data[key] as Float else defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            if (key != null && data.containsKey(key)) data[key] as Boolean else defValue
        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = values?.toMutableSet()
                }
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    pending.remove(key)
                    removals.add(key)
                }
            }
            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                pending.clear()
                removals.clear()
            }
            override fun commit(): Boolean {
                commitCount += 1
                if (!commitSucceeds) return false
                flush()
                return true
            }
            override fun apply() {
                applyCount += 1
                flush()
            }
            private fun flush() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }

    private fun save(record: LockdownPairRecord) = AirPlayPersistence.saveLockdownRecord(context, record)

    private fun load(phone: String) = AirPlayPersistence.loadLockdownRecord(context, deviceKey(phone))

    private fun ids(): List<String> =
        prefs.getString("lockdown_record_ids", null)?.split(',')?.filter(String::isNotEmpty) ?: emptyList()

    private fun id(phone: String): String = sha256Hex(deviceKey(phone))

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun String.decodeHex(): ByteArray =
        ByteArray(length / 2) { index -> substring(index * 2, index * 2 + 2).toInt(16).toByte() }

    private fun deviceKey(phone: String) =
        "-----BEGIN RSA PUBLIC KEY-----\n$phone\n-----END RSA PUBLIC KEY-----\n".toByteArray()

    private fun record(
        phone: String,
        hostId: String = "HOST-$phone",
        hostPrivateKey: String = "host-private-$phone",
    ) = LockdownPairRecord.restore(
        hostId = hostId,
        systemBuid = "BUID-$phone",
        wifiMacAddress = "aa:bb:cc:dd:ee:ff",
        devicePublicKeyPem = deviceKey(phone),
        deviceCertificatePem = "device-cert-$phone".toByteArray(),
        hostPrivateKeyPem = hostPrivateKey.toByteArray(),
        hostCertificatePem = "host-cert-$phone".toByteArray(),
        rootPrivateKeyPem = "root-private-$phone".toByteArray(),
        rootCertificatePem = "root-cert-$phone".toByteArray(),
    )

    /** Writes [record] in the per-iPhone layout, as a newer build would. */
    private fun writeStored(record: LockdownPairRecord) {
        val recordId = sha256Hex(record.devicePublicKeyPem)
        val ids = (listOf(recordId) + ids().filter { it != recordId }).joinToString(",")
        prefs.edit()
            .putString("lockdown.$recordId.host_id", record.hostId)
            .putString("lockdown.$recordId.system_buid", record.systemBuid)
            .putString("lockdown.$recordId.wifi_mac", record.wifiMacAddress)
            .putString("lockdown.$recordId.device_public", record.devicePublicKeyPem.toHex())
            .putString("lockdown.$recordId.device_cert", record.deviceCertificatePem.toHex())
            .putString("lockdown.$recordId.host_private", record.hostPrivateKeyPem.toHex())
            .putString("lockdown.$recordId.host_cert", record.hostCertificatePem.toHex())
            .putString("lockdown.$recordId.root_private", record.rootPrivateKeyPem.toHex())
            .putString("lockdown.$recordId.root_cert", record.rootCertificatePem.toHex())
            .putString("lockdown_record_ids", ids)
            .commit()
    }

    /** The nine flat keys releases up to 0.2.22 wrote for their single record. */
    private fun writeLegacy(record: LockdownPairRecord) {
        prefs.edit()
            .putString("lockdown_host_id", record.hostId)
            .putString("lockdown_system_buid", record.systemBuid)
            .putString("lockdown_wifi_mac", record.wifiMacAddress)
            .putString("lockdown_device_public", record.devicePublicKeyPem.toHex())
            .putString("lockdown_device_cert", record.deviceCertificatePem.toHex())
            .putString("lockdown_host_private", record.hostPrivateKeyPem.toHex())
            .putString("lockdown_host_cert", record.hostCertificatePem.toHex())
            .putString("lockdown_root_private", record.rootPrivateKeyPem.toHex())
            .putString("lockdown_root_cert", record.rootCertificatePem.toHex())
            .commit()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private companion object {
        val LEGACY_KEYS = listOf(
            "lockdown_host_id", "lockdown_system_buid", "lockdown_wifi_mac", "lockdown_device_public",
            "lockdown_device_cert", "lockdown_host_private", "lockdown_host_cert", "lockdown_root_private",
            "lockdown_root_cert",
        )
        val RETAINED_KEYS = LEGACY_KEYS.map { it.replace("lockdown_", "lockdown_retained.") }
    }
}
