package com.example.hub.games

import android.webkit.ValueCallback
import android.webkit.WebView
import com.example.hub.session.StorageBootstrap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Silicon Beryllium Deus at `https://demonin.com/games/siliconBerylliumDeus/`.
 * The native save is IndexedDB `sibede`. Capture snapshots that database.
 * `save()` is not a window function. Unequal valid saves stay unordered.
 */
class SiliconBerylliumDeusAdapter : GameAdapter {
    override val adapterId: String = "silicon-beryllium-deus-adapter"
    override val adapterVersion: String = "1.0.0"
    override val storageKey: String = SiliconBerylliumDeusSave.STORAGE_KEY
    override val usesSaveEnvelope: Boolean = true
    override val readinessScript: String = JS_READY
    override val storageEntries: List<StorageEntry> = listOf(
        StorageEntry(SiliconBerylliumDeusSave.PRIMARY, required = true, role = StorageRole.PROGRESS),
        StorageEntry(SiliconBerylliumDeusSave.SETTINGS, required = false, role = StorageRole.PREFERENCE),
    )

    @Volatile
    private var freshness: CaptureFreshness = CaptureFreshness.PERSISTED

    override fun captureFreshness(): CaptureFreshness = freshness

    override suspend fun probe(webView: WebView): Boolean {
        val result = withTimeoutOrNull(5_000L) { evaluateJs(webView, JS_PROBE) }
        return unwrapJsResult(result) == "true"
    }

    override suspend fun awaitReady(webView: WebView, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ready = withTimeoutOrNull(500L) { evaluateJs(webView, JS_READY) }
            if (unwrapJsResult(ready) == "true") return true
            delay(400L)
        }
        return false
    }

    override suspend fun capture(webView: WebView, result: QualificationResult): String? =
        captureBundle(webView, result)?.let { SaveEnvelope.encode(it.slots) }

    override suspend fun captureBundle(webView: WebView, result: QualificationResult): SaveBundle? {
        freshness = CaptureFreshness.PERSISTED
        val envelope = snapshotEnvelope(webView) ?: return null
        val decoded = SaveEnvelope.decode(envelope, envelopePolicy())
        if (decoded !is EnvelopeDecode.Ok) return null
        val primary = decoded.bundle.slot(SiliconBerylliumDeusSave.PRIMARY)?.value ?: return null
        if (!SiliconBerylliumDeusSave.acceptable(primary)) return null
        return decoded.bundle
    }

    override suspend fun validate(payload: String): Boolean = standingOf(payload) != null

    override suspend fun prepareRestore(payload: String): String = payload

    override suspend fun verifyLoaded(webView: WebView, importedPayload: String): Boolean {
        val peeked = peekStorage(webView)
        if (peeked !is PeekOutcome.Value) return false
        return storageAgrees(peeked.payload, importedPayload)
    }

    override suspend fun peekStorage(webView: WebView): PeekOutcome {
        val envelope = snapshotEnvelope(webView) ?: return PeekOutcome.Failed
        if (envelope == "empty") return PeekOutcome.Empty
        if (envelope == "failed") return PeekOutcome.Failed
        val decoded = SaveEnvelope.decode(envelope, envelopePolicy())
        if (decoded !is EnvelopeDecode.Ok) return PeekOutcome.Failed
        val primary = decoded.bundle.slot(SiliconBerylliumDeusSave.PRIMARY)?.value
        if (primary.isNullOrBlank()) return PeekOutcome.Empty
        return PeekOutcome.Value(SaveEnvelope.encode(decoded.bundle.slots))
    }

    override suspend fun confirmBootstrap(webView: WebView): Boolean {
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            val raw = withTimeoutOrNull(2_000L) { evaluateJs(webView, JS_BOOTSTRAP) }
            val marker = unwrapJsResult(raw)
            if (StorageBootstrap.markerConfirms(marker)) return true
            if (marker == "error") return false
            delay(100L)
        }
        return false
    }

    override fun summarize(payload: String?): SaveSummary {
        if (payload.isNullOrBlank()) {
            return SaveSummary(SaveStanding.ABSENT, null, "No save", 0)
        }
        val parsed = primaryParsed(payload)
            ?: return SaveSummary(SaveStanding.INVALID, null, "Silicon Beryllium Deus save rejected", payload.length)
        val standing = when {
            parsed.newerThanObserved -> SaveStanding.UNORDERABLE
            SiliconBerylliumDeusSave.fresh(parsed) -> SaveStanding.FRESH
            else -> SaveStanding.PROGRESSED
        }
        val detail = "schema=${parsed.schema} version=${parsed.version} records=${parsed.recordCount}" +
            " introSeen=${parsed.introSeen}" +
            if (parsed.newerThanObserved) " newer=opaque" else ""
        return SaveSummary(standing, parsed.schema, detail, payload.length)
    }

    override fun compare(livePayload: String?, storedPayload: String?): SaveComparison {
        val storedStanding = summarize(storedPayload).standing
        if (storedStanding == SaveStanding.ABSENT) return SaveComparison.NO_SNAPSHOT
        val liveStanding = summarize(livePayload).standing
        if (liveStanding == SaveStanding.ABSENT) return SaveComparison.LIVE_MISSING
        if (liveStanding == SaveStanding.INVALID || storedStanding == SaveStanding.INVALID) {
            return SaveComparison.INCONCLUSIVE
        }
        if (livePayload != null && storedPayload != null && storageAgrees(livePayload, storedPayload)) {
            return SaveComparison.MATCH
        }
        return SaveComparison.INCONCLUSIVE
    }

    override fun classifyProgress(candidate: String?, reference: String?): ProgressionClass {
        if (candidate.isNullOrBlank()) return ProgressionClass.INVALID
        val current = summarize(candidate).standing
        if (current == SaveStanding.INVALID || current == SaveStanding.ABSENT) return ProgressionClass.INVALID
        if (reference.isNullOrBlank()) return ProgressionClass.ADVANCED
        if (storageAgrees(candidate, reference)) return ProgressionClass.EQUAL
        val previous = summarize(reference).standing
        if (current == SaveStanding.FRESH && previous == SaveStanding.PROGRESSED) {
            return ProgressionClass.REGRESSED
        }
        return ProgressionClass.UNORDERED
    }

    fun sameSeed(livePayload: String?, storedPayload: String?): Boolean {
        val live = primaryParsed(livePayload) ?: return false
        val stored = primaryParsed(storedPayload) ?: return false
        return live.seed == stored.seed
    }

    override fun chooseStored(candidates: List<String>): String? {
        val pointer = candidates.firstOrNull() ?: return null
        val standing = summarize(pointer).standing
        return if (
            standing == SaveStanding.FRESH ||
            standing == SaveStanding.PROGRESSED ||
            standing == SaveStanding.UNORDERABLE
        ) {
            pointer
        } else {
            null
        }
    }

    override suspend fun acceptsRuntime(webView: WebView, importedPayload: String): Boolean =
        runtimeVerdict(webView, importedPayload) == RuntimeVerdict.ACCEPTED

    override suspend fun runtimeVerdict(webView: WebView, importedPayload: String): RuntimeVerdict {
        val expected = primaryParsed(importedPayload) ?: return RuntimeVerdict.REJECTED
        if (!awaitReady(webView, 5_000L)) return RuntimeVerdict.DEFERRED
        val raw = withTimeoutOrNull(5_000L) { evaluateJs(webView, JS_RUNTIME) } ?: return RuntimeVerdict.DEFERRED
        val text = unwrapJsResult(raw) ?: return RuntimeVerdict.DEFERRED
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return RuntimeVerdict.DEFERRED
        }
        if (!json.optBoolean("readyDoc", false)) return RuntimeVerdict.DEFERRED
        val seed = json.optDouble("seed", Double.NaN)
        if (!seed.isFinite()) return RuntimeVerdict.REJECTED
        return if (seed == expected.seed) RuntimeVerdict.ACCEPTED else RuntimeVerdict.REJECTED
    }

    override suspend fun confirmNativeLoad(webView: WebView, intendedPayload: String?): RuntimeVerdict {
        if (intendedPayload.isNullOrBlank()) {
            return if (awaitReady(webView, 5_000L)) RuntimeVerdict.ACCEPTED else RuntimeVerdict.DEFERRED
        }
        return runtimeVerdict(webView, intendedPayload)
    }

    override suspend fun nativeImport(webView: WebView, exportText: String): ImportOutcome {
        val unpacked = SiliconBerylliumDeusSave.decodeExportText(exportText)
            ?: SiliconBerylliumDeusSave.decodeExport(exportText.toByteArray(Charsets.ISO_8859_1))
            ?: return ImportOutcome.Dispatched("rejected")
        val envelope = SaveEnvelope.encode(
            listOf(StorageSlot(SiliconBerylliumDeusSave.PRIMARY, unpacked)),
        )
        return if (replaceStoredSave(webView, envelope)) {
            ImportOutcome.Dispatched("replaced")
        } else {
            ImportOutcome.Dispatched("failed")
        }
    }

    override suspend fun replaceStoredSave(webView: WebView, payload: String): Boolean {
        val decoded = SaveEnvelope.decode(payload, envelopePolicy())
        val envelope = if (decoded is EnvelopeDecode.Ok) {
            payload
        } else {
            val unpacked = SiliconBerylliumDeusSave.decodeExportText(payload) ?: return false
            SaveEnvelope.encode(
                listOf(StorageSlot(SiliconBerylliumDeusSave.PRIMARY, unpacked)),
            )
        }
        val start = "(function(){ try {" +
            SiliconBerylliumDeusSave.JS_LIB +
            " window.__hubSbdWriteResult = null;" +
            " window.__hubSbdWrite(" + JSONObject.quote(envelope) + ").then(function(){" +
            "  window.__hubSbdWriteResult = 'ok';" +
            " }).catch(function(){ window.__hubSbdWriteResult = 'failed'; });" +
            " return 'pending';" +
            "} catch (e) { return 'failed'; } })()"
        val started = unwrapJsResult(withTimeoutOrNull(5_000L) { evaluateJs(webView, start) })
        if (started == "failed") return false
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            val status = unwrapJsResult(
                withTimeoutOrNull(2_000L) {
                    evaluateJs(webView, "(function(){ return window.__hubSbdWriteResult || 'pending'; })()")
                },
            )
            if (status == "ok") return true
            if (status == "failed") return false
            delay(100L)
        }
        return false
    }

    private suspend fun snapshotEnvelope(webView: WebView): String? {
        withTimeoutOrNull(5_000L) { evaluateJs(webView, SiliconBerylliumDeusSave.JS_PEEK_START) }
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            val raw = withTimeoutOrNull(2_000L) { evaluateJs(webView, SiliconBerylliumDeusSave.JS_PEEK_STATUS) }
            val text = unwrapJsResult(raw)
            if (text != null && text != "pending") return text
            delay(100L)
        }
        return null
    }

    private fun standingOf(payload: String): SiliconBerylliumDeusSave.Parsed? = primaryParsed(payload)

    private fun primaryParsed(payload: String?): SiliconBerylliumDeusSave.Parsed? {
        val primary = primaryOf(payload) ?: return null
        return SiliconBerylliumDeusSave.parse(primary)
    }

    private fun primaryOf(payload: String?): String? {
        if (payload.isNullOrBlank()) return null
        if (SaveEnvelope.looksLikeEnvelope(payload)) {
            val decoded = SaveEnvelope.decode(payload, envelopePolicy())
            if (decoded !is EnvelopeDecode.Ok) return null
            return decoded.bundle.slot(SiliconBerylliumDeusSave.PRIMARY)?.value
        }
        return payload.takeIf { SiliconBerylliumDeusSave.acceptable(it) }
    }

    private fun storageAgrees(live: String, stored: String): Boolean {
        if (live == stored) return true
        val livePrimary = primaryOf(live) ?: return false
        val storedPrimary = primaryOf(stored) ?: return false
        return livePrimary == storedPrimary
    }

    private suspend fun evaluateJs(webView: WebView, script: String): String? {
        val deferred = CompletableDeferred<String?>()
        val callback: ValueCallback<String?> = ValueCallback { deferred.complete(it) }
        webView.evaluateJavascript(script, callback)
        return deferred.await()
    }

    companion object {
        private val JS_PROBE =
            "(function(){ return !!(document.getElementById('screen') &&" +
                " (location.href || '').indexOf('siliconBerylliumDeus') >= 0); })()"
        internal val JS_READY =
            "(function(){" +
                " if (window.__hubStorageBootstrap) return false;" +
                " if (!document.getElementById('screen')) return false;" +
                " return !!window.sibede;" +
                "})()"
        private val JS_BOOTSTRAP =
            "(function(){ return window.__hubStorageBootstrap || ''; })()"
        private val JS_RUNTIME =
            "(function(){" +
                " if (!window.sibede || !window.sibede.world) return JSON.stringify({readyDoc:false});" +
                " return JSON.stringify({readyDoc:true, seed: window.sibede.world.seed," +
                " introSeen: !!window.sibede.introSeen, powerWaiting: !!window.sibede.powerWaiting," +
                " playable: !!window.sibedeReady});" +
                "})()"
    }
}
