package com.example.hub.games

import com.example.hub.session.DocumentPhase
import com.example.hub.session.StorageBootstrap
import com.example.hub.ui.isSbdUrl
import com.example.hub.ui.wantsDocumentLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SiliconBerylliumDeusAdapterTest {
    private val adapter = SiliconBerylliumDeusAdapter()

    @Test
    fun catalogueMatchesTheLivePage() {
        val definition = File("src/main/assets/games/silicon-beryllium-deus.json").takeIf { it.isFile }
            ?: File("app/src/main/assets/games/silicon-beryllium-deus.json")
        val result = GameDefinitionValidator().validate(definition.readText())
        assertTrue(result.errors.joinToString(), result.valid)
        assertEquals("silicon-beryllium-deus-adapter", adapter.adapterId)
        assertEquals("1.0.0", adapter.adapterVersion)
        assertTrue(adapter.usesSaveEnvelope)
        assertEquals(SiliconBerylliumDeusSave.STORAGE_KEY, adapter.storageKey)
        assertNull(adapter.qualificationFixture)
        assertTrue(definition.readText().contains("demonin.com/games/siliconBerylliumDeus"))
        assertTrue(definition.readText().contains("https://demonin.com"))
        assertEquals("silicon-beryllium-deus-adapter", GameAdapters.create(adapter.adapterId)?.adapterId)
    }

    @Test
    fun nativeSaveRoundTripAndRejectsGarbage() {
        val fresh = unpacked(seed = 11.0, mined = 0.0, stage = 0, records = 0)
        val played = unpacked(seed = 11.0, mined = 4.0, stage = 1, records = 1)
        assertTrue(SiliconBerylliumDeusSave.acceptable(fresh))
        assertTrue(SiliconBerylliumDeusSave.fresh(SiliconBerylliumDeusSave.parse(fresh)!!))
        assertFalse(SiliconBerylliumDeusSave.fresh(SiliconBerylliumDeusSave.parse(played)!!))
        assertFalse(SiliconBerylliumDeusSave.acceptable("not a save"))
        assertFalse(SiliconBerylliumDeusSave.acceptable("""{"format":"other","version":1,"schema":7,"meta":{"seed":1},"records":[]}"""))
        val gzip = SiliconBerylliumDeusSave.encodeExport(played)
        assertEquals(played, SiliconBerylliumDeusSave.decodeExport(gzip))
        val newer = unpacked(seed = 11.0, mined = 4.0, stage = 1, records = 1, schema = 8)
        assertTrue(SiliconBerylliumDeusSave.acceptable(newer))
        assertTrue(SiliconBerylliumDeusSave.parse(newer)!!.newerThanObserved)
    }

    @Test
    fun nativeMetadataWithoutChunksIsNotAnEmptyDatabase() {
        val metadataOnly = unpacked(seed = 11.0, mined = 0.0, stage = 0, records = 0)
            .replace("introSeen\":false", "introSeen\":true")
        val payload = envelope(metadataOnly)
        assertEquals(SaveStanding.PROGRESSED, adapter.summarize(payload).standing)
        assertTrue(adapter.summarize(payload).detail.contains("records=0 introSeen=true"))
        assertEquals(SaveStanding.ABSENT, adapter.summarize(null).standing)
        assertEquals(SaveStanding.INVALID, adapter.summarize("""{"format":"sibede-save","version":1,"schema":7,"meta":{},"records":[]}""").standing)
        assertEquals(SaveComparison.LIVE_MISSING, adapter.compare(null, payload))
        assertEquals(SaveComparison.MATCH, adapter.compare(payload, payload))
    }

    @Test
    fun envelopeKeepsSettingsAndDoesNotRankUnequalSaves() = runBlocking {
        val fresh = envelope(unpacked(seed = 3.0, mined = 0.0, stage = 0, records = 0))
        val played = envelope(unpacked(seed = 3.0, mined = 9.0, stage = 2, records = 2), settings = """{"volume":0.2}""")
        val other = envelope(unpacked(seed = 4.0, mined = 1.0, stage = 1, records = 1))
        assertTrue(adapter.validate(fresh))
        assertTrue(adapter.validate(played))
        assertEquals(SaveStanding.FRESH, adapter.summarize(fresh).standing)
        assertEquals(SaveStanding.PROGRESSED, adapter.summarize(played).standing)
        assertEquals(SaveComparison.MATCH, adapter.compare(played, played))
        assertEquals(SaveComparison.INCONCLUSIVE, adapter.compare(played, other))
        assertTrue(adapter.sameSeed(played, envelope(unpacked(seed = 3.0, mined = 1.0, stage = 1, records = 1))))
        assertFalse(adapter.sameSeed(played, other))
        assertEquals(ProgressionClass.REGRESSED, adapter.classifyProgress(fresh, played))
        assertEquals(ProgressionClass.UNORDERED, adapter.classifyProgress(played, other))
        val decoded = SaveEnvelope.decode(played, adapter.envelopePolicy()) as EnvelopeDecode.Ok
        assertEquals("""{"volume":0.2}""", decoded.bundle.slot(SiliconBerylliumDeusSave.SETTINGS)?.value)
        assertEquals(played, adapter.chooseStored(listOf(played)))
        assertFalse(adapter.validate("truncated"))
        val newer = envelope(unpacked(seed = 3.0, mined = 9.0, stage = 2, records = 2, schema = 8))
        assertEquals(SaveStanding.UNORDERABLE, adapter.summarize(newer).standing)
        assertEquals(newer, adapter.chooseStored(listOf(newer)))
    }

    @Test
    fun indexedDbBootstrapDoesNotChangeLocalStorageDocuments() {
        val shark = StorageBootstrap.document(DocumentPhase.WRITE, "shark_inc_save", "abc")
        assertTrue(shark.contains("localStorage.setItem"))
        assertFalse(shark.contains("indexedDB"))
        val peek = StorageBootstrap.document(DocumentPhase.PEEK, SiliconBerylliumDeusSave.STORAGE_KEY, null)
        assertTrue(peek.contains("__hubStorageBootstrap='pending'"))
        assertTrue(peek.contains("indexedDB.open('sibede'"))
        assertFalse(peek.contains("localStorage.setItem(\"sibede\""))
        val write = StorageBootstrap.document(
            DocumentPhase.WRITE,
            SiliconBerylliumDeusSave.STORAGE_KEY,
            envelope(unpacked(seed = 1.0, mined = 0.0, stage = 0, records = 0)),
        )
        assertTrue(write.contains("__hubSbdWrite"))
        assertTrue(write.contains("__hubStorageBootstrap='write'"))
        assertTrue(StorageBootstrap.usesIndexedDb("sibede"))
        assertFalse(StorageBootstrap.usesIndexedDb("trimpSave1"))
        assertFalse(StorageBootstrap.markerConfirms("pending"))
    }

    @Test
    fun layoutScriptIsIdempotentAndDoesNotTouchSaves() {
        val script = SiliconBerylliumDeusLayout.injectionScript()
        assertTrue(script.contains(SiliconBerylliumDeusLayout.MARKER))
        assertTrue(script.contains("__hubSbdInput"))
        assertTrue(script.contains("touchstart"))
        assertTrue(script.contains("document.addEventListener('touchmove'"))
        assertTrue(script.contains("document.addEventListener('touchend'"))
        assertTrue(script.contains("document.addEventListener('touchcancel'"))
        assertTrue(script.contains("visibilitychange"))
        assertTrue(script.contains("pagehide"))
        assertTrue(script.contains("__hubSbdRetry"))
        assertTrue(script.contains("isTrusted"))
        assertTrue(script.contains("fitCanvas"))
        assertTrue(script.contains("innerWidth"))
        assertTrue(script.contains("clientWidth"))
        assertTrue(script.contains("clientHeight"))
        assertTrue(script.contains("transform = 'none'"))
        assertTrue(script.contains("buttons: buttons"))
        assertFalse(script.contains("localStorage"))
        assertFalse(script.contains("indexedDB"))
        assertFalse(script.contains("location.reload"))
        assertTrue(SiliconBerylliumDeusLayout.cancelGestureScript().contains(SiliconBerylliumDeusLayout.CANCEL_MARKER))
        assertTrue(isSbdUrl(SiliconBerylliumDeusSave.LAUNCH_URL))
        assertFalse(wantsDocumentLayout(SiliconBerylliumDeusSave.LAUNCH_URL))
    }

    private fun envelope(save: String, settings: String? = null): String =
        SaveEnvelope.encode(
            listOf(
                StorageSlot(SiliconBerylliumDeusSave.PRIMARY, save),
                StorageSlot(SiliconBerylliumDeusSave.SETTINGS, settings),
            ),
        )

    private fun unpacked(
        seed: Double,
        mined: Double,
        stage: Int,
        records: Int,
        schema: Int = 7,
    ): String {
        val recordJson = (0 until records).joinToString(",") { index ->
            """{"key":$index,"edits":null,"explored":null}"""
        }
        return """{"format":"sibede-save","version":1,"schema":$schema,"meta":{"schema":$schema,"seed":$seed,"mined":$mined,"stage":$stage,"introSeen":false},"records":[$recordJson]}"""
    }
}
