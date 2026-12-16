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
        assertEquals("1.2.0", adapter.adapterVersion)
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
        assertEquals(SaveComparison.LIVE_AHEAD, adapter.compare(other, played))
        assertEquals(ProgressionClass.ADVANCED, adapter.classifyProgress(other, played))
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
        assertTrue(EtherealFarmAdapter.JS_CAPTURE.contains("localstorageNameHTML"))
        assertTrue(EtherealFarmAdapter.JS_CAPTURE.contains("a&&a(b)"))
        assertTrue(EtherealFarmAdapter.JS_CAPTURE.contains("86400"))
        assertTrue(EtherealFarmAdapter.JS_CAPTURE.contains(".done="))
        assertTrue(EtherealFarmAdapter.JS_CAPTURE.contains(".Kp="))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains("settings_save"))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains("settings_button"))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains(".click("))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains("settings_export"))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains("g_numautosaves"))
        assertFalse(EtherealFarmAdapter.JS_CAPTURE.contains("simulateOffline"))
        assertFalse(EtherealFarmAdapter.JS_BOOT_OBSERVER.contains("prototype.getItem"))
        assertTrue(EtherealFarmAdapter.JS_READY.contains(EtherealFarmSave.TITLE))
        assertTrue(EtherealFarmAdapter.JS_READY.contains("settings_button"))
        assertTrue(EtherealFarmAdapter.JS_READY.contains("role=\"cell\""))
    }

    @Test
    fun measuredCountersOrderOfflineProgressAndLeaveZeroProgressEqual() {
        val start = "1700000000"
        val stored = measured(ticks = "500", runtime = "100", start = start)
        val shortGap = measured(ticks = "515", runtime = "105", start = start, body = 'B')
        val longGap = measured(ticks = "20000", runtime = "7300", start = start, body = 'C')
        val sameCounters = measured(ticks = "500", runtime = "100", start = start, body = 'D')
        val paused = measured(ticks = "500", runtime = "100", start = start, paused = true, body = 'E')
        val reset = measured(ticks = "800", runtime = "140", start = start, tree = "0", body = 'F')
        val fewerPlants = measured(ticks = "800", runtime = "140", start = start, planted = "1", body = 'G')
        val fresh = measured(ticks = "0", runtime = "0", start = "1700001000", tree = "0", tree2 = "0", planted = "0", resets = "0")
        val otherGame = measured(ticks = "900", runtime = "200", start = "1700005000", body = 'H')
        val contradiction = measured(ticks = "800", runtime = "1", start = start, body = 'I')
        val huge = measured(ticks = "1" + "0".repeat(20), runtime = "100000", start = start, body = 'J')
        val huger = measured(ticks = "2" + "0".repeat(20), runtime = "100001", start = start, body = 'K')

        assertEquals(SaveComparison.LIVE_AHEAD, adapter.compare(shortGap, stored))
        assertEquals(ProgressionClass.ADVANCED, adapter.classifyProgress(shortGap, stored))
        assertEquals(SaveComparison.LIVE_AHEAD, adapter.compare(longGap, stored))
        assertEquals(ProgressionClass.ADVANCED, adapter.classifyProgress(longGap, stored))
        assertEquals(SaveComparison.MATCH, adapter.compare(sameCounters, stored))
        assertEquals(ProgressionClass.EQUAL, adapter.classifyProgress(sameCounters, stored))
        assertEquals(ProgressionClass.EQUAL, adapter.classifyProgress(paused, stored))
        assertEquals(ProgressionClass.ADVANCED, adapter.classifyProgress(reset, stored))
        assertEquals(ProgressionClass.ADVANCED, adapter.classifyProgress(fewerPlants, stored))
        assertEquals(SaveComparison.LIVE_BEHIND, adapter.compare(fresh, stored))
        assertEquals(ProgressionClass.REGRESSED, adapter.classifyProgress(fresh, stored))
        assertEquals(ProgressionClass.ADVANCED, adapter.classifyProgress(fresh, null))
        assertEquals(ProgressionClass.INCOMPARABLE, adapter.classifyProgress(otherGame, stored))
        assertEquals(SaveComparison.INCONCLUSIVE, adapter.compare(otherGame, stored))
        assertEquals(ProgressionClass.INCOMPARABLE, adapter.classifyProgress(contradiction, stored))
        assertEquals(ProgressionClass.ADVANCED, adapter.classifyProgress(huger, huge))
        assertTrue(adapter.summarize(stored).detail.contains("gameTicks=500"))
        assertFalse(adapter.summarize(stored).detail.contains(stored))
    }

    @Test
    fun sameTicksBucketWithoutCountersIsUnavailableNotAFailedRestore() {
        val left = envelope(modern(525445, 4, 'A'))
        val right = envelope(modern(525445, 4, 'B'))
        assertEquals(SaveComparison.INCONCLUSIVE, adapter.compare(right, left))
        assertEquals(ProgressionClass.UNORDERED, adapter.classifyProgress(right, left))
        val staleSidecar = envelope(
            modern(525445, 4, 'C'),
            progress = org.json.JSONObject()
                .put("v", 1)
                .put("start", "1700000000")
                .put("ticks", "5")
                .put("runtime", "1")
                .toString(),
        )
        assertEquals(ProgressionClass.UNORDERED, adapter.classifyProgress(staleSidecar, left))
        assertNull(EtherealFarmProgress.describe(staleSidecar))
        val primary = modern(525445, 4, 'D')
        val wrongFingerprint = envelope(
            primary,
            progress = org.json.JSONObject()
                .put("v", 2)
                .put("sha256", "0".repeat(64))
                .put("start", "1700000000")
                .put("ticks", "500")
                .put("runtime", "10")
                .toString(),
        )
        assertEquals(ProgressionClass.UNORDERED, adapter.classifyProgress(wrongFingerprint, left))
        assertNull(EtherealFarmProgress.describe(wrongFingerprint))
        val legacy = envelope(
            modern(525445, 4, 'E'),
            progress = org.json.JSONObject()
                .put("v", 1)
                .put("start", "1700000000")
                .put("ticks", "500")
                .put("runtime", "10")
                .toString(),
        )
        assertEquals(ProgressionClass.UNORDERED, adapter.classifyProgress(legacy, left))
        assertNull(EtherealFarmProgress.describe(legacy))
    }

    @Test
    fun nativeLoadRejectsAnEmptyOrFreshStartAndAcceptsTheCheckpoint() {
        val intended = measured(ticks = "500", runtime = "100")
        val primary = SaveEnvelope.decode(intended, adapter.envelopePolicy()).let { decoded ->
            (decoded as EnvelopeDecode.Ok).bundle.slot(EtherealFarmSave.PRIMARY)!!.value
        }
        assertEquals(
            RuntimeVerdict.REJECTED,
            EtherealFarmProgress.nativeLoad(intended, bootSeen = true, hadPrimary = false, bootPrimary = null, currentPrimary = null),
        )
        assertEquals(
            RuntimeVerdict.DEFERRED,
            EtherealFarmProgress.nativeLoad(intended, bootSeen = true, hadPrimary = true, bootPrimary = primary, currentPrimary = null),
        )
        val freshPrimary = SaveEnvelope.decode(
            measured(ticks = "0", runtime = "0", start = "1700001000", tree = "0", tree2 = "0", planted = "0", resets = "0"),
            adapter.envelopePolicy(),
        ).let { (it as EnvelopeDecode.Ok).bundle.slot(EtherealFarmSave.PRIMARY)!!.value }
        assertEquals(
            RuntimeVerdict.REJECTED,
            EtherealFarmProgress.nativeLoad(intended, bootSeen = false, hadPrimary = null, bootPrimary = null, currentPrimary = freshPrimary),
        )
        assertEquals(
            RuntimeVerdict.DEFERRED,
            EtherealFarmProgress.nativeLoad(intended, bootSeen = false, hadPrimary = null, bootPrimary = null, currentPrimary = null),
        )
        assertEquals(
            RuntimeVerdict.ACCEPTED,
            EtherealFarmProgress.nativeLoad(null, bootSeen = true, hadPrimary = false, bootPrimary = null, currentPrimary = null),
        )
    }

    @Test
    fun runtimeVerdictRequiresMemoryAndDoesNotTreatAMissingSidecarAsCorrupt() {
        val intended = measured(ticks = "500", runtime = "100")
        val primary = (SaveEnvelope.decode(intended, adapter.envelopePolicy()) as EnvelopeDecode.Ok)
            .bundle.slot(EtherealFarmSave.PRIMARY)!!.value!!
        val same = runtimeMemory("1700000000", "500", "100")
        val matched = EtherealFarmProgress.verifyRuntime(intended, runtimeObservation(same, PayloadDigest.sha256(primary)))
        assertEquals(RuntimeVerdict.ACCEPTED, matched.verdict)
        assertEquals("sidecar-SAME", matched.reason)

        val ahead = EtherealFarmProgress.verifyRuntime(
            intended,
            runtimeObservation(runtimeMemory("1700000000", "800", "120"), PayloadDigest.sha256(primary)),
        )
        assertEquals(RuntimeVerdict.ACCEPTED, ahead.verdict)
        assertEquals("sidecar-AHEAD", ahead.reason)

        val fresh = EtherealFarmProgress.verifyRuntime(
            intended,
            runtimeObservation(
                runtimeMemory("1700001000", "0", "0", tree = "0", planted = "0"),
                PayloadDigest.sha256(primary),
                recovery = true,
            ),
        )
        assertEquals(RuntimeVerdict.REJECTED, fresh.verdict)
        assertFalse(fresh.reason.contains("corrupt"))

        val otherGame = EtherealFarmProgress.verifyRuntime(
            intended,
            runtimeObservation(runtimeMemory("1700001001", "500", "100"), PayloadDigest.sha256(primary)),
        )
        assertEquals(RuntimeVerdict.REJECTED, otherGame.verdict)
        assertEquals("sidecar-DIFFERENT", otherGame.reason)

        val computing = EtherealFarmProgress.verifyRuntime(
            intended,
            runtimeObservation(same, PayloadDigest.sha256(primary), computing = true),
        )
        assertEquals(RuntimeVerdict.DEFERRED, computing.verdict)
        assertEquals("computing", computing.reason)

        val missing = EtherealFarmProgress.verifyRuntime(
            intended,
            runtimeObservation(same, PayloadDigest.sha256(primary), stateFound = false),
        )
        assertEquals(RuntimeVerdict.DEFERRED, missing.verdict)

        val headerPrimary = modern(525445, 4, 'E')
        val headerOnly = envelope(headerPrimary, progress = null)
        val legacyMemory = runtimeMemory("1", EtherealFarmProgress.ticksForCode(4).toString(), "1", tree = "1", planted = "1")
        val legacy = EtherealFarmProgress.verifyRuntime(
            headerOnly,
            runtimeObservation(legacyMemory, PayloadDigest.sha256(headerPrimary)),
        )
        assertEquals(RuntimeVerdict.ACCEPTED, legacy.verdict)
        assertEquals("legacy", legacy.reason)
        assertFalse(legacy.reason.contains("corrupt"))

        val versionOne = envelope(
            headerPrimary,
            org.json.JSONObject().put("v", 1).put("start", "1").put("ticks", "1500").put("runtime", "1").toString(),
        )
        val versionOneDecision = EtherealFarmProgress.verifyRuntime(
            versionOne,
            runtimeObservation(legacyMemory, PayloadDigest.sha256(headerPrimary)),
        )
        assertEquals(RuntimeVerdict.ACCEPTED, versionOneDecision.verdict)
        assertFalse(versionOneDecision.reason.contains("corrupt"))

        val decodedSame = EtherealFarmProgress.verifyRuntime(
            headerOnly,
            runtimeObservation(legacyMemory, PayloadDigest.sha256(headerPrimary), decoded = legacyMemory, decoderCount = 1),
        )
        assertEquals(RuntimeVerdict.ACCEPTED, decodedSame.verdict)
        assertEquals("decoded-SAME", decodedSame.reason)

        val decodedOther = EtherealFarmProgress.verifyRuntime(
            headerOnly,
            runtimeObservation(
                legacyMemory,
                PayloadDigest.sha256(headerPrimary),
                decoded = runtimeMemory("9", "1", "1", tree = "1", planted = "1"),
                decoderCount = 1,
            ),
        )
        assertEquals(RuntimeVerdict.REJECTED, decodedOther.verdict)
        assertTrue(decodedOther.reason.startsWith("decoded-"))

        val freshLegacy = EtherealFarmProgress.verifyRuntime(
            headerOnly,
            runtimeObservation(
                runtimeMemory("1", "0", "0", tree = "0", planted = "0"),
                PayloadDigest.sha256(headerPrimary),
            ),
        )
        assertEquals(RuntimeVerdict.REJECTED, freshLegacy.verdict)
        assertEquals("fresh-memory", freshLegacy.reason)

        val started = EtherealFarmProgress.verifyRuntime(null, runtimeObservation(same, null))
        assertEquals(RuntimeVerdict.ACCEPTED, started.verdict)
        assertEquals("fresh-game", started.reason)
    }

    @Test
    fun runtimeProbeReadsMemoryAndTheWriteHoldDoesNotSave() {
        val probe = EtherealFarmAdapter.jsRuntimeProbe("EF")
        assertFalse(probe.contains("saveNow"))
        assertFalse(probe.contains("saveFn("))
        assertTrue(probe.contains(EtherealFarmAdapter.BUNDLE_DECODE))
        assertTrue(probe.contains("Loading failed"))
        val held = EtherealFarmAdapter.bootScript(holdWrites = true)
        assertTrue(held.contains("__hubEfHold"))
        assertFalse(held.contains("saveNow"))
        val open = EtherealFarmAdapter.JS_BOOT_OBSERVER
        assertTrue(open.contains("__hubEfBoot"))
        assertFalse(open.contains("prototype.getItem"))
    }

    @Test
    fun captureWaitsForASafeMeasuredSaveAndDoesNotTouchTheMenu() {
        assertNull(
            EtherealFarmProgress.captureBlock(
                computing = false,
                dialogListKnown = true,
                dialogUnsafe = false,
                saveFunctions = 1,
                manual = false,
                predicateCount = 1,
                predicateValue = true,
                predicateThrew = false,
                measured = true,
            ),
        )
        assertNull(
            EtherealFarmProgress.captureBlock(false, true, false, 1, true, 0, false, false, true),
        )
        assertEquals(
            "computing",
            EtherealFarmProgress.captureBlock(true, true, false, 1, false, 1, true, false, true),
        )
        assertEquals(
            "dialog",
            EtherealFarmProgress.captureBlock(false, true, true, 1, false, 1, true, false, true),
        )
        assertEquals(
            "dialog",
            EtherealFarmProgress.captureBlock(false, false, false, 1, false, 1, true, false, true),
        )
        assertEquals(
            "protected",
            EtherealFarmProgress.captureBlock(false, true, false, 1, false, 1, false, false, true),
        )
        assertEquals(
            "predicate-missing",
            EtherealFarmProgress.captureBlock(false, true, false, 1, false, 0, null, false, true),
        )
        assertEquals(
            "predicate-ambiguous",
            EtherealFarmProgress.captureBlock(false, true, false, 1, false, 2, null, false, true),
        )
        assertEquals(
            "predicate-error",
            EtherealFarmProgress.captureBlock(false, true, false, 1, false, 1, null, true, true),
        )
        assertEquals(
            "nosave",
            EtherealFarmProgress.captureBlock(false, true, false, 0, false, 1, true, false, true),
        )
        assertEquals(
            "unmeasured",
            EtherealFarmProgress.captureBlock(false, true, false, 1, false, 1, true, false, false),
        )
        assertTrue(EtherealFarmAdapter.etherealSaveSource(EtherealFarmAdapter.BUNDLE_SAVE))
        assertTrue(EtherealFarmAdapter.etherealGuardSource(EtherealFarmAdapter.BUNDLE_GUARD))
        assertFalse(
            EtherealFarmAdapter.etherealGuardSource(
                "function MT(a){return a?Oz(a,io)>0?6:Oz(a,Ao)>0?5:Oz(a,Ap)>0||Oz(a,Iq)>0?4:0:7}",
            ),
        )
        assertEquals(64, EtherealFarmAdapter.BUNDLE_SHA256.length)
        assertTrue(EtherealFarmAdapter.JS_BOOT_OBSERVER.contains("__hubEfBoot"))
        assertTrue(EtherealFarmAdapter.JS_CAPTURE.contains("isGuard"))
        assertTrue(EtherealFarmAdapter.jsCapture(manual = true).contains("var manual = true"))
        assertFalse(EtherealFarmAdapter.jsCapture(manual = true).contains("settings_save"))
    }

    @Test
    fun sharkAndFeContractsStayIndependentOfEtherealOrdering() = runBlocking {
        val fe = Fe000000Adapter()
        val json = org.json.JSONObject()
            .put("boost", 4)
            .put("currentTab", "main")
            .put("generators", org.json.JSONArray(listOf(1, 2)))
            .put("lastUpdate", 99)
            .put("prestigePower", 8)
            .put("stars", "1.5e3")
            .toString()
        val wrapped = Fe000000Adapter.encodeSave(json)
        val changed = Fe000000Adapter.encodeSave(org.json.JSONObject(json).put("stars", "9").toString())
        assertEquals(SaveComparison.LIVE_AHEAD, fe.compare(changed, wrapped))
        assertEquals(ProgressionClass.UNORDERED, fe.classifyProgress(changed, wrapped))

        val shark = SharkIncrementalAdapter()
        val payload = sharkPayload()
        assertEquals(SaveComparison.MATCH, shark.compare(payload, payload))
        assertEquals(ProgressionClass.EQUAL, shark.classifyProgress(payload, payload))
        assertEquals(ProgressionClass.ADVANCED, shark.classifyProgress(payload, null))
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
        progress: String? = null,
    ): String = SaveEnvelope.encode(
        listOf(
            StorageSlot(EtherealFarmSave.PRIMARY, primary),
            StorageSlot(EtherealFarmSave.UNDO, undo),
            StorageSlot(EtherealFarmSave.SUCCESS, null),
            StorageSlot(EtherealFarmSave.PREV_VERSION, null),
            StorageSlot(EtherealFarmSave.RECOVER, null),
            StorageSlot(EtherealFarmSave.DAILY1, daily1),
            StorageSlot(EtherealFarmSave.DAILY2, null),
            StorageSlot(EtherealFarmProgress.KEY, progress),
        ),
    )

    private fun runtimeMemory(
        start: String,
        ticks: String,
        runtime: String,
        tree: String = "2",
        planted: String = "3",
    ): EtherealFarmProgress.RuntimeMemory = EtherealFarmProgress.RuntimeMemory(
        start = start.toBigDecimal(),
        ticks = ticks.toBigInteger(),
        runtime = runtime.toBigDecimal(),
        tree = tree.toBigDecimal(),
        tree2 = "0".toBigDecimal(),
        planted = planted.toBigDecimal(),
        resets = "0".toBigDecimal(),
        paused = false,
    )

    private fun runtimeObservation(
        memory: EtherealFarmProgress.RuntimeMemory,
        primarySha: String?,
        decoded: EtherealFarmProgress.RuntimeMemory? = null,
        decoderCount: Int = 0,
        computing: Boolean = false,
        stateFound: Boolean = true,
        recovery: Boolean = false,
    ): EtherealFarmProgress.RuntimeObservation = EtherealFarmProgress.RuntimeObservation(
        saveFound = true,
        stateFound = stateFound,
        computing = computing,
        recovery = recovery,
        memory = memory,
        primarySha256 = primarySha,
        decoded = decoded,
        decoderCount = decoderCount,
    )

    private fun measured(
        ticks: String,
        runtime: String,
        start: String = "1700000000",
        tree: String = "2",
        tree2: String = "1",
        planted: String = "3",
        resets: String = "0",
        paused: Boolean = false,
        body: Char = 'A',
    ): String {
        val code = EtherealFarmProgress.ticksCode(ticks.toBigInteger())
        val primary = modern(525445, code, body)
        val progress = org.json.JSONObject()
            .put("v", 2)
            .put("sha256", PayloadDigest.sha256(primary))
            .put("start", start)
            .put("ticks", ticks)
            .put("runtime", runtime)
            .put("tree", tree)
            .put("tree2", tree2)
            .put("planted", planted)
            .put("resets", resets)
            .put("paused", paused)
            .toString()
        return envelope(primary, progress = progress)
    }

    private fun modern(version: Int, ticks: Int, body: Char = 'A'): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val header = "EF" +
            alphabet[(version shr 18) and 63] +
            alphabet[(version shr 12) and 63] +
            alphabet[(version shr 6) and 63] +
            alphabet[version and 63] +
            alphabet[ticks]
        return header + body.toString().repeat(15)
    }

    private fun sharkPayload(): String {
        val json = org.json.JSONObject()
            .put("VERSION", 3)
            .put("feature", 4)
            .put("totalTimePlayed", 345_600)
            .put("shark_level", org.json.JSONObject().put("s", 1).put("e", 20).put("c", org.json.JSONArray().put(1)))
            .put("total_fish", org.json.JSONObject().put("s", 1).put("e", 15).put("c", org.json.JSONArray().put(1)))
            .put("prestige", org.json.JSONObject().put("times", 2))
            .put("core", org.json.JSONObject().put("times", 1))
            .put("humanoid", org.json.JSONObject().put("times", 0))
            .put("singularity", org.json.JSONObject().put("first", false))
        return java.util.Base64.getEncoder().encodeToString(json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun legacyTooOld(): String = "EFABHA" + "A".repeat(16)

    private fun legacyJustNewEnough(): String = "EFBAIA" + "A".repeat(16)

    companion object {
        private const val EIGHT_HOURS = 8L * 60L * 60L * 1000L
    }
}
