package com.example.hub.games

import android.webkit.ValueCallback
import android.webkit.WebView
import com.example.hub.session.StorageBootstrap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Ethereal Farm 0.18.5 at `https://lodev.org/etherealfarm/`.
 *
 * The live page sets `localstorageNameHTML` to `ef_state`. The minified
 * bundle does not publish `saveNow` or `state`. Capture presses the game's
 * own settings save control. Undo is a resume candidate only when the
 * primary key is absent, which is the game's `loadFromLocalStorage` rule.
 * Daily, success, previous-version, and recover keys are restored and not ranked.
 *
 * Time catch-up is `update()` reading `state.prevtime`. Hub does not call
 * a second offline function.
 */
class EtherealFarmAdapter : GameAdapter {
    override val adapterId: String = "ethereal-farm-adapter"
    override val adapterVersion: String = "1.0.0"
    override val storageKey: String = EtherealFarmSave.PRIMARY
    override val usesSaveEnvelope: Boolean = true
    override val readinessScript: String = JS_READY
    override val storageEntries: List<StorageEntry> = listOf(
        StorageEntry(EtherealFarmSave.PRIMARY, required = true, role = StorageRole.PROGRESS),
    ) + EtherealFarmSave.BACKUPS.map { name ->
        StorageEntry(name, required = false, role = StorageRole.BACKUP)
    }

    @Volatile
    private var decline: String? = null

    override fun captureDecline(): String? = decline

    override fun offlineSupport(): OfflineSupport = OfflineSupport(
        OfflineCapability.ELAPSED_TIME,
        "Ethereal Farm applies elapsed time in update() from state.prevtime. " +
            "A gap over 300 seconds shows Computing. Hub does not add a second calculation.",
    )

    override suspend fun probe(webView: WebView): Boolean {
        val result = withTimeoutOrNull(5_000L) { evaluateJs(webView, JS_PROBE) }
        return result == "true"
    }

    override suspend fun awaitReady(webView: WebView, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ready = withTimeoutOrNull(500L) { evaluateJs(webView, JS_READY) }
            if (ready == "true") return true
            delay(400L)
        }
        return false
    }

    override suspend fun capture(webView: WebView, result: QualificationResult): String? =
        captureBundle(webView, result)?.let { SaveEnvelope.encode(it.slots) }

    override suspend fun captureBundle(webView: WebView, result: QualificationResult): SaveBundle? {
        decline = null
        val raw = withTimeoutOrNull(15_000L) { evaluateJs(webView, JS_CAPTURE) } ?: return null
        val text = unwrapJsResult(raw) ?: return null
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return null
        }
        if (json.optBoolean("deferred", false)) {
            decline = when (json.optString("reason")) {
                "computing" -> DECLINE_COMPUTING
                else -> DECLINE_NO_SAVE
            }
            return null
        }
        if (json.has("error")) {
            decline = json.optString("error") +
                " label=" + json.optString("label") +
                " before=" + json.optInt("before") +
                " after=" + json.optInt("after")
            return null
        }
        if (!json.optBoolean("armed", false)) return null
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            delay(100L)
            val saved = withTimeoutOrNull(2_000L) { evaluateJs(webView, JS_CAPTURE_READ) } ?: continue
            val savedText = unwrapJsResult(saved) ?: continue
            if (savedText == "pending" || savedText == "failed") continue
            val savedJson = try {
                JSONObject(savedText)
            } catch (_: Exception) {
                continue
            }
            return acceptedBundle(savedJson)
        }
        decline = "no-write"
        return null
    }

    private fun acceptedBundle(json: JSONObject): SaveBundle? {
        val bundle = readSlots(json)
        if (standingOf(SaveEnvelope.encode(bundle.slots)) != null) return bundle
        val primary = bundle.slot(EtherealFarmSave.PRIMARY)?.value
        decline = "rejected len=" + (primary?.length ?: 0) +
            " head=" + (primary?.take(8) ?: "none")
        return null
    }

    override suspend fun validate(payload: String): Boolean = standingOf(payload) != null

    override suspend fun prepareRestore(payload: String): String = payload

    override suspend fun verifyLoaded(webView: WebView, importedPayload: String): Boolean {
        val peeked = peekStorage(webView)
        return peeked is PeekOutcome.Value && peeked.payload == importedPayload
    }

    override suspend fun peekStorage(webView: WebView): PeekOutcome {
        val raw = try {
            withTimeoutOrNull(5_000L) { evaluateJs(webView, JS_PEEK) }
        } catch (_: Exception) {
            return PeekOutcome.Failed
        } ?: return PeekOutcome.Failed
        val text = unwrapJsResult(raw) ?: return PeekOutcome.Failed
        if (text == "failed") return PeekOutcome.Failed
        if (text == "empty") return PeekOutcome.Empty
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return PeekOutcome.Failed
        }
        val bundle = readSlots(json)
        if (bundle.slots.all { it.value == null }) return PeekOutcome.Empty
        return PeekOutcome.Value(SaveEnvelope.encode(bundle.slots))
    }

    override suspend fun confirmBootstrap(webView: WebView): Boolean {
        val raw = withTimeoutOrNull(2_000L) { evaluateJs(webView, JS_BOOTSTRAP) }
        return StorageBootstrap.markerConfirms(unwrapJsResult(raw))
    }

    override fun summarize(payload: String?): SaveSummary {
        if (payload.isNullOrBlank()) {
            return SaveSummary(SaveStanding.ABSENT, null, "No save", 0)
        }
        val viewed = standingOf(payload)
            ?: return SaveSummary(SaveStanding.INVALID, null, "Ethereal Farm save rejected", payload.length)
        val detail = "version=${viewed.header.version} ticks=${viewed.header.ticksCode} " +
            "source=${viewed.source} backups=${viewed.backups}"
        return SaveSummary(viewed.standing, viewed.header.version, detail, payload.length)
    }

    override fun classifyProgress(candidate: String?, reference: String?): ProgressionClass {
        if (candidate.isNullOrBlank() || standingOf(candidate) == null) return ProgressionClass.INVALID
        if (reference.isNullOrBlank()) return ProgressionClass.ADVANCED
        if (standingOf(reference) == null) return ProgressionClass.INCOMPARABLE
        if (candidate == reference) return ProgressionClass.EQUAL
        return ProgressionClass.UNORDERED
    }

    override fun chooseStored(candidates: List<String>): String? {
        val pointer = candidates.firstOrNull() ?: return null
        val standing = summarize(pointer).standing
        return if (standing == SaveStanding.FRESH || standing == SaveStanding.PROGRESSED) pointer else null
    }

    override suspend fun acceptsRuntime(webView: WebView, importedPayload: String): Boolean {
        if (standingOf(importedPayload) == null) return false
        val raw = try {
            withTimeoutOrNull(5_000L) { evaluateJs(webView, JS_RUNTIME) }
        } catch (_: Exception) {
            return false
        } ?: return false
        val text = unwrapJsResult(raw) ?: return false
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return false
        }
        if (json.optString("prefix") != EtherealFarmSave.PREFIX) return false
        if (json.optString("title") != EtherealFarmSave.TITLE) return false
        val decoded = SaveEnvelope.decode(importedPayload, envelopePolicy())
        if (decoded !is EnvelopeDecode.Ok) return false
        return decoded.bundle.slots.all { slot -> storedValue(json, slot.name) == slot.value }
    }

    private fun readSlots(json: JSONObject): SaveBundle {
        val names = listOf(EtherealFarmSave.PRIMARY) + EtherealFarmSave.BACKUPS
        return SaveBundle(names.map { name -> StorageSlot(name, storedValue(json, name)) })
    }

    private fun storedValue(json: JSONObject, name: String): String? {
        if (!json.has(name) || json.isNull(name)) return null
        return json.optString(name, "").ifBlank { null }
    }

    /**
     * A present primary that fails the header is not replaced by undo.
     * The game only reads undo when the primary key is empty.
     */
    private fun standingOf(payload: String): Viewed? {
        val decoded = SaveEnvelope.decode(payload, envelopePolicy())
        if (decoded !is EnvelopeDecode.Ok) return null
        val primary = decoded.bundle.slot(EtherealFarmSave.PRIMARY)?.value
        val undo = decoded.bundle.slot(EtherealFarmSave.UNDO)?.value
        if (primary != null && !EtherealFarmSave.acceptable(primary)) return null
        if (undo != null && !EtherealFarmSave.acceptable(undo)) return null
        for (name in EtherealFarmSave.BACKUPS) {
            val value = decoded.bundle.slot(name)?.value
            if (value != null && !EtherealFarmSave.acceptable(value)) return null
        }
        val source = when {
            primary != null -> primary
            undo != null -> undo
            else -> return null
        }
        val header = EtherealFarmSave.header(source) ?: return null
        val present = EtherealFarmSave.BACKUPS.filter { name ->
            decoded.bundle.slot(name)?.value != null
        }
        return Viewed(
            header = header,
            standing = if (header.ticksCode == 0) SaveStanding.FRESH else SaveStanding.PROGRESSED,
            source = if (primary != null) "primary" else "undo",
            backups = if (present.isEmpty()) "none" else present.joinToString(","),
        )
    }

    private suspend fun evaluateJs(webView: WebView, script: String): String? {
        val deferred = CompletableDeferred<String?>()
        val callback: ValueCallback<String?> = ValueCallback { deferred.complete(it) }
        webView.evaluateJavascript(script, callback)
        return deferred.await()
    }

    private data class Viewed(
        val header: EtherealFarmSave.Header,
        val standing: SaveStanding,
        val source: String,
        val backups: String,
    )

    companion object {
        private const val DECLINE_COMPUTING =
            "Capture deferred: Computing is on screen. Last good snapshot was kept."
        private const val DECLINE_NO_SAVE =
            "Capture deferred: the save control is missing. Last good snapshot was kept."

        private val KEYS_JS =
            "[" + (listOf(EtherealFarmSave.PRIMARY) + EtherealFarmSave.BACKUPS)
                .joinToString(",") { JSONObject.quote(it) } + "]"

        private val JS_READ =
            "function readKeys(){" +
                " var names = $KEYS_JS;" +
                " var out = {};" +
                " for (var i = 0; i < names.length; i++) {" +
                " var value = localStorage.getItem(names[i]);" +
                " out[names[i]] = value;" +
                " }" +
                " return out;" +
                "}"

        private val JS_PROBE =
            "(function(){ return window.localstorageNameHTML === '${EtherealFarmSave.PREFIX}' ||" +
                " (document.title || '').indexOf('Ethereal Farm') === 0; })()"

        internal val JS_READY =
            "(function(){" +
                " if (window.__hubStorageBootstrap) return false;" +
                " if (document.title !== '${EtherealFarmSave.TITLE}') return false;" +
                " if (window.localstorageNameHTML !== '${EtherealFarmSave.PREFIX}') return false;" +
                " var button = document.getElementById('settings_button');" +
                " if (!button) return false;" +
                " var buttonBox = button.getBoundingClientRect();" +
                " if (!(buttonBox.width > 1 && buttonBox.height > 1)) return false;" +
                " var nodes = document.querySelectorAll('canvas, [role=\"cell\"], .pixelated');" +
                " for (var i = 0; i < nodes.length; i++) {" +
                " var box = nodes[i].getBoundingClientRect();" +
                " if (box.width > 1 && box.height > 1) return true;" +
                " }" +
                " return false;" +
                "})()"

        internal val JS_CAPTURE =
            "(function(){" +
                " try {" +
                " if (window.localstorageNameHTML !== '${EtherealFarmSave.PREFIX}') return JSON.stringify({error:'prefix'});" +
                " function computing(){" +
                " var nodes = document.body ? document.body.querySelectorAll('div') : [];" +
                " for (var i = 0; i < nodes.length; i++) {" +
                " var node = nodes[i];" +
                " var text = (node.innerText || '').replace(/\\s+/g, ' ').trim();" +
                " if (text.length > 24) continue;" +
                " if (text !== 'Computing' && text !== 'Computing Paused' && text.indexOf('Computing ') !== 0) continue;" +
                " var rect = node.getBoundingClientRect();" +
                " if (rect.width > 1 && rect.height > 1) return true;" +
                " }" +
                " return false;" +
                " }" +
                " if (computing()) return JSON.stringify({deferred:true, reason:'computing'});" +
                " var save = document.getElementById('settings_save');" +
                " if (!save) {" +
                " var gear = document.getElementById('settings_button');" +
                " if (!gear) return JSON.stringify({deferred:true, reason:'no-save'});" +
                " gear.click();" +
                " save = document.getElementById('settings_save');" +
                " }" +
                " if (!save) return JSON.stringify({deferred:true, reason:'no-save'});" +
                " window.__efCaptureBefore = localStorage.getItem('${EtherealFarmSave.PRIMARY}');" +
                " save.click();" +
                " return JSON.stringify({armed:true});" +
                " } catch (e) { return JSON.stringify({error:'storage'}); }" +
                "})()"

        private val JS_CAPTURE_READ =
            "(function(){" +
                " try {" +
                " var after = localStorage.getItem('${EtherealFarmSave.PRIMARY}');" +
                " if (after == null || after === '' || after === window.__efCaptureBefore) return 'pending';" +
                " $JS_READ" +
                " return JSON.stringify(readKeys());" +
                " } catch (e) { return 'failed'; }" +
                "})()"

        private val JS_PEEK =
            "(function(){" +
                " try {" +
                " $JS_READ" +
                " var keys = readKeys();" +
                " var any = false;" +
                " for (var name in keys) { if (keys[name] != null && keys[name] !== '') any = true; }" +
                " if (!any) return 'empty';" +
                " return JSON.stringify(keys);" +
                " } catch (e) { return 'failed'; }" +
                "})()"

        private val JS_BOOTSTRAP =
            "(function(){ return window.__hubStorageBootstrap || ''; })()"

        private val JS_RUNTIME =
            "(function(){" +
                " try {" +
                " $JS_READ" +
                " var keys = readKeys();" +
                " keys.prefix = window.localstorageNameHTML || '';" +
                " keys.title = document.title || '';" +
                " return JSON.stringify(keys);" +
                " } catch (e) { return JSON.stringify({error:'storage'}); }" +
                "})()"
    }
}
