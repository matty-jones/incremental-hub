package com.example.hub.games

import com.example.hub.session.ClockConfidence
import com.example.hub.session.DocumentPhase
import com.example.hub.session.MeasuredAbsence
import com.example.hub.session.ResumeAction
import com.example.hub.session.ResumeInput
import com.example.hub.session.StorageBootstrap
import com.example.hub.session.planBackgroundResume
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EtherealFarmAdapterTest {
    private val adapter = EtherealFarmAdapter()

    @Test
    fun catalogueMatchesTheLivePage() {
        val definition = File("src/main/assets/games/ethereal-farm.json").takeIf { it.isFile }
            ?: File("app/src/main/assets/games/ethereal-farm.json")
        val result = GameDefinitionValidator().validate(definition.readText())
        assertTrue(result.errors.joinToString(), result.valid)
        assertEquals("ethereal-farm-adapter", adapter.adapterId)
        assertEquals("1.0.0", adapter.adapterVersion)
        assertTrue(adapter.usesSaveEnvelope)
        assertEquals(EtherealFarmSave.PRIMARY, adapter.storageKey)
        assertNull(adapter.qualificationFixture)
        assertTrue(definition.readText().contains("525445"))
        assertTrue(definition.readText().contains("05a2d00e"))
        assertTrue(definition.readText().contains("180000"))
        assertFalse(definition.readText().contains("state_soft"))
    }

    @Test
    fun headerCeilingRejectsANewerOrOlderOrBrokenSave() {
        val current = modern(EtherealFarmSave.MAX_VERSION, 0)
        assertTrue(current.startsWith("EFCASFA"))
        assertEquals(525445, EtherealFarmSave.header(current)?.version)
        assertEquals(0, EtherealFarmSave.header(current)?.ticksCode)
        assertTrue(EtherealFarmSave.acceptable(current))
        assertTrue(EtherealFarmSave.fresh(current))
        val progressed = modern(EtherealFarmSave.MAX_VERSION, 1)
        assertEquals(1, EtherealFarmSave.header(progressed)?.ticksCode)
        assertFalse(EtherealFarmSave.fresh(progressed))
        assertFalse(EtherealFarmSave.acceptable(modern(525446, 1)))
        assertTrue(modern(525446, 1).startsWith("EFCASG"))
        assertFalse(EtherealFarmSave.acceptable(legacyTooOld()))
        assertTrue(EtherealFarmSave.acceptable(legacyJustNewEnough()))
        assertEquals(4104, EtherealFarmSave.header(legacyJustNewEnough())?.version)
        assertFalse(EtherealFarmSave.acceptable("EFCASF"))
        assertFalse(EtherealFarmSave.acceptable("ZZ" + "A".repeat(30)))
        assertFalse(EtherealFarmSave.acceptable(current.dropLast(1) + "*"))
        assertFalse(EtherealFarmSave.acceptable("A".repeat(10_000_001)))
    }

    @Test
    fun envelopeKeepsPrimaryAndDoesNotRankBackups() = runBlocking {
        val fresh = envelope(modern(525445, 0))
        val played = envelope(modern(525445, 4), undo = modern(525445, 1))
        val other = envelope(modern(525445, 8))
        assertTrue(adapter.validate(fresh))
        assertTrue(adapter.validate(played))
        assertEquals(SaveStanding.FRESH, adapter.summarize(fresh).standing)
        assertEquals(SaveStanding.PROGRESSED, adapter.summarize(played).standing)
        assertTrue(adapter.summarize(played).detail.contains("source=primary"))
        assertTrue(adapter.summarize(played).detail.contains("ef_state_undo"))
        assertFalse(adapter.summarize(played).detail.contains(played))
        assertEquals(SaveComparison.MATCH, adapter.compare(played, played))
        assertEquals(SaveComparison.INCONCLUSIVE, adapter.compare(other, played))
        assertEquals(ProgressionClass.UNORDERED, adapter.classifyProgress(other, played))
        assertEquals(ProgressionClass.EQUAL, adapter.classifyProgress(played, played))
        assertEquals(played, adapter.chooseStored(listOf(played, other)))

        val withDaily = envelope(modern(525445, 1), daily1 = modern(525445, 40))
        assertTrue(adapter.summarize(withDaily).detail.contains("source=primary"))
        assertTrue(adapter.summarize(withDaily).detail.contains("ticks=1"))
        assertEquals(withDaily, adapter.chooseStored(listOf(withDaily)))
        val dailyOnly = envelope(primary = null, daily1 = modern(525445, 40))
        assertEquals(SaveStanding.INVALID, adapter.summarize(dailyOnly).standing)
        assertNull(adapter.chooseStored(listOf(dailyOnly, withDaily)))

        val undoOnly = envelope(primary = null, undo = modern(525445, 3))
        assertEquals(SaveStanding.PROGRESSED, adapter.summarize(undoOnly).standing)
        assertTrue(adapter.summarize(undoOnly).detail.contains("source=undo"))
        assertEquals(undoOnly, adapter.chooseStored(listOf(undoOnly)))
        val corruptPrimary = envelope(primary = "EFCASF", undo = modern(525445, 3))
        assertEquals(SaveStanding.INVALID, adapter.summarize(corruptPrimary).standing)
        assertNull(adapter.chooseStored(listOf(corruptPrimary)))
    }

    @Test
    fun missingUndoIsRemovedOnRestore() {
        val payload = envelope(modern(525445, 2), undo = null)
        val decoded = SaveEnvelope.decode(payload, adapter.envelopePolicy()) as EnvelopeDecode.Ok
        assertNull(decoded.bundle.slot(EtherealFarmSave.UNDO)?.value)
        assertEquals(payload, runBlocking { adapter.prepareRestore(payload) })
        val document = StorageBootstrap.document(DocumentPhase.WRITE, EtherealFarmSave.PRIMARY, payload)
        assertTrue(document.contains(EtherealFarmSave.UNDO))
        assertTrue(document.contains("removeItem"))
        assertFalse(document.contains("ef_state_manual"))
        assertFalse(document.contains("ef_state_daily3"))
    }

    @Test
    fun elapsedTimeDoesNotStartASecondCalculation() {
        val support = adapter.offlineSupport()
        assertEquals(OfflineCapability.ELAPSED_TIME, support.capability)
        assertTrue(support.summary.contains("update()"))
        assertTrue(support.summary.contains("state.prevtime"))
        val warm = planBackgroundResume(resume(sameBoot = true))
        assertEquals(ResumeAction.ELAPSED, warm.action)
        assertNotEquals("ran", warm.report)
        assertFalse(warm.mention)
        val restarted = planBackgroundResume(resume(sameBoot = false))
        assertEquals(ResumeAction.DELEGATE_TO_LOAD, restarted.action)
        assertNotEquals("ran", restarted.report)
        assertTrue(EtherealFarmAdapter.JS_CAPTURE.contains("settings_save"))
        assertTrue(EtherealFarmAdapter.JS_CAPTURE.contains("settings_button"))
        assertTrue(EtherealFarmAdapter.JS_CAPTURE.contains("localstorageNameHTML"))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains("settings_export"))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains("g_numautosaves"))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains("simulateOffline"))
        assertTrue(EtherealFarmAdapter.JS_READY.contains(EtherealFarmSave.TITLE))
        assertTrue(EtherealFarmAdapter.JS_READY.contains("settings_button"))
        assertTrue(EtherealFarmAdapter.JS_READY.contains("role=\"cell\""))
    }

    @Test
    fun betaReasonNineIsSkippedForThisVersion() {
        // utils_save.js still names reason 9, but decState at 05a2d00 never returns it.
        // A header-valid save is not a beta fixture and is not failed for one.
        assertTrue(EtherealFarmSave.acceptable(modern(525445, 2)))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains("beta"))
    }

    private fun resume(sameBoot: Boolean) = ResumeInput(
        gameId = "ethereal-farm",
        displayName = "Ethereal Farm",
        capability = OfflineCapability.ELAPSED_TIME,
        absence = MeasuredAbsence(EIGHT_HOURS, EIGHT_HOURS, ClockConfidence.AGREED),
        checkpointCommitted = true,
        checkpointHandled = false,
        sameBoot = sameBoot,
        inspection = null,
        checkpointSha256 = "abc",
    )

    private fun envelope(
        primary: String?,
        undo: String? = null,
        daily1: String? = null,
    ): String = SaveEnvelope.encode(
        listOf(
            StorageSlot(EtherealFarmSave.PRIMARY, primary),
            StorageSlot(EtherealFarmSave.UNDO, undo),
            StorageSlot(EtherealFarmSave.SUCCESS, null),
            StorageSlot(EtherealFarmSave.PREV_VERSION, null),
            StorageSlot(EtherealFarmSave.RECOVER, null),
            StorageSlot(EtherealFarmSave.DAILY1, daily1),
            StorageSlot(EtherealFarmSave.DAILY2, null),
        ),
    )

    private fun modern(version: Int, ticks: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val header = "EF" +
            alphabet[(version shr 18) and 63] +
            alphabet[(version shr 12) and 63] +
            alphabet[(version shr 6) and 63] +
            alphabet[version and 63] +
            alphabet[ticks]
        return header + "A".repeat(15)
    }

    private fun legacyTooOld(): String = "EFABHA" + "A".repeat(16)

    private fun legacyJustNewEnough(): String = "EFBAIA" + "A".repeat(16)

    companion object {
        private const val EIGHT_HOURS = 8L * 60L * 60L * 1000L
    }
}
