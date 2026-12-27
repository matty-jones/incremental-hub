package com.example.hub.games

import android.webkit.ValueCallback
import android.webkit.WebView
import com.example.hub.session.StorageBootstrap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Ethereal Farm at `https://lodev.org/etherealfarm/`.
 *
 * The live page sets `localstorageNameHTML` to `ef_state`. Capture calls the
 * game's save function only when exactly one short function matches stable
 * game-logic markers. Otherwise Hub reads the persisted keys. Undo is a
 * resume candidate only when the primary key is absent. Daily, success,
 * previous-version, and recover keys are restored and not ranked.
 * `ef_hub_progress` is Hub's optional measurement and is not a game key.
 *
 * Time catch-up is `update()` reading `state.prevtime`. Hub does not call
 * a second offline function.
 */
class EtherealFarmAdapter : GameAdapter {
    override val adapterId: String = "ethereal-farm-adapter"
    override val adapterVersion: String = "1.3.0"
    override val storageKey: String = EtherealFarmSave.PRIMARY
    override val usesSaveEnvelope: Boolean = true
    override val readinessScript: String = JS_READY
    override val storageEntries: List<StorageEntry> = listOf(
        StorageEntry(EtherealFarmSave.PRIMARY, required = true, role = StorageRole.PROGRESS),
    ) + EtherealFarmSave.BACKUPS.map { name ->
        StorageEntry(name, required = false, role = StorageRole.BACKUP)
    } + StorageEntry(EtherealFarmProgress.KEY, required = false, role = StorageRole.PREFERENCE)

    @Volatile
    private var decline: String? = null

    @Volatile
    private var purpose: CapturePurpose = CapturePurpose.PERIODIC

    @Volatile
    private var freshness: CaptureFreshness = CaptureFreshness.CURRENT

    @Volatile
    private var report: String? = null

    @Volatile
    internal var lastRuntimeDecision: RuntimeDecision? = null

    override fun captureDecline(): String? = decline

    override fun beginCapture(purpose: CapturePurpose) {
        this.purpose = purpose
        decline = null
        freshness = CaptureFreshness.CURRENT
        report = null
    }

    override fun captureFreshness(): CaptureFreshness = freshness

    override fun captureReport(): String? = report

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
        freshness = CaptureFreshness.CURRENT
        val started = evaluateCapture(webView, JS_CAPTURE) ?: return null
        val json = if (started.optBoolean("pending")) awaitCapture(webView, started) else started
        report = captureLine(json)
        if (json.optBoolean("deferred", false) && !json.optBoolean("persistedOnly", false)) {
            decline = declineFor(json.optString("reason"))
            return null
        }
        if (json.optBoolean("persistedOnly", false)) {
            freshness = CaptureFreshness.PERSISTED
        }
        if (!json.optBoolean("ok", false)) return null
        val keys = json.optJSONObject("keys") ?: return null
        val bundle = acceptedBundle(keys) ?: return null
        decline = null
        return bundle
    }

    private suspend fun awaitCapture(webView: WebView, started: JSONObject): JSONObject {
        val deadline = System.currentTimeMillis() + 15_000L
        var latest = started
        while (System.currentTimeMillis() < deadline) {
            delay(200L)
            val polled = evaluateCapture(webView, JS_CAPTURE_STATUS) ?: continue
            latest = polled
            if (!polled.optBoolean("pending")) return polled
        }
        val stored = evaluateCapture(webView, JS_PERSISTED_READ)
        if (stored != null && stored.optBoolean("ok")) {
            stored.put("reason", "callback-timeout")
            return stored
        }
        latest.put("pending", false)
        latest.put("ok", false)
        latest.put("deferred", true)
        latest.put("reason", "callback-timeout")
        return latest
    }

    private suspend fun evaluateCapture(webView: WebView, script: String): JSONObject? {
        val raw = withTimeoutOrNull(15_000L) { evaluateJs(webView, script) } ?: return null
        val text = unwrapJsResult(raw) ?: return null
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            null
        }
    }

    private fun captureLine(json: JSONObject): String {
        val before = json.optInt("primaryBefore", -1)
        val after = json.optInt("primaryAfter", -1)
        return "capture purpose=${purpose.name.lowercase()} saveCount=${json.optInt("saveCount", -1)} " +
            "method=${json.optString("method")} callback=${json.optString("callback")} " +
            "persistedOnly=${json.optBoolean("persistedOnly")} reason=${json.optString("reason")} " +
            "primaryBefore=$before primaryAfter=$after"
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
        val measured = EtherealFarmProgress.describe(payload)
        val detail = "version=${viewed.header.version} ticks=${viewed.header.ticksCode} " +
            "source=${viewed.source} backups=${viewed.backups}" +
            (if (viewed.header.newerThanObserved) " newer=opaque" else "") +
            (if (measured == null) "" else " $measured")
        return SaveSummary(viewed.standing, viewed.header.version, detail, payload.length)
    }

    override fun compare(livePayload: String?, storedPayload: String?): SaveComparison =
        EtherealFarmProgress.compare(livePayload, storedPayload)

    override fun classifyProgress(candidate: String?, reference: String?): ProgressionClass =
        EtherealFarmProgress.classify(candidate, reference)

    override suspend fun confirmNativeLoad(webView: WebView, intendedPayload: String?): RuntimeVerdict {
        val decision = readNativeLoad(webView, intendedPayload)
        lastRuntimeDecision = decision
        return decision.verdict
    }

    override suspend fun runtimeVerdict(webView: WebView, importedPayload: String): RuntimeVerdict {
        if (standingOf(importedPayload) == null) return RuntimeVerdict.REJECTED
        val ready = awaitReady(webView, 5_000L)
        if (!ready) return RuntimeVerdict.DEFERRED
        val evidence = readLoadEvidence(webView) ?: return RuntimeVerdict.DEFERRED
        if (evidence.optBoolean("computing")) return RuntimeVerdict.DEFERRED
        if (evidence.optBoolean("loadingFailed")) return RuntimeVerdict.REJECTED
        if (evidence.optString("prefix") != EtherealFarmSave.PREFIX) return RuntimeVerdict.REJECTED
        val decoded = SaveEnvelope.decode(importedPayload, envelopePolicy())
        if (decoded !is EnvelopeDecode.Ok) return RuntimeVerdict.REJECTED
        val matched = decoded.bundle.slots.all { slot -> storedValue(evidence, slot.name) == slot.value }
        return if (matched) RuntimeVerdict.ACCEPTED else RuntimeVerdict.REJECTED
    }

    private suspend fun readNativeLoad(
        webView: WebView,
        intendedPayload: String?,
    ): RuntimeDecision {
        val evidence = readLoadEvidence(webView)
        if (evidence == null || evidence.has("error")) {
            return RuntimeDecision(
                RuntimeVerdict.ACCEPTED,
                "unmeasured",
                EtherealFarmProgress.describe(intendedPayload) ?: "none",
                "unavailable",
                false,
                "",
            )
        }
        return EtherealFarmProgress.nativeLoad(
            intendedPayload,
            bootSeen = evidence.optBoolean("bootSeen"),
            hadPrimary = if (evidence.has("hadPrimary") && !evidence.isNull("hadPrimary")) {
                evidence.optBoolean("hadPrimary")
            } else {
                null
            },
            currentPrimary = evidence.optString("current").ifBlank { null },
            loadingFailed = evidence.optBoolean("loadingFailed"),
        )
    }

    private suspend fun readLoadEvidence(webView: WebView): JSONObject? {
        val raw = try {
            withTimeoutOrNull(5_000L) { evaluateJs(webView, JS_LOAD_EVIDENCE) }
        } catch (_: Exception) {
            return null
        } ?: return null
        val text = unwrapJsResult(raw) ?: return null
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            null
        }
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

    private fun readSlots(json: JSONObject): SaveBundle {
        val names = listOf(EtherealFarmSave.PRIMARY) +
            EtherealFarmSave.BACKUPS +
            EtherealFarmProgress.KEY
        return SaveBundle(names.map { name -> StorageSlot(name, storedValue(json, name)) })
    }

    private fun declineFor(reason: String): String = when (reason) {
        "computing" -> DECLINE_COMPUTING
        "callback-timeout" -> DECLINE_CALLBACK
        else -> DECLINE_NO_SAVE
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
        val standing = when {
            header.newerThanObserved -> SaveStanding.UNORDERABLE
            header.ticksCode == 0 -> SaveStanding.FRESH
            else -> SaveStanding.PROGRESSED
        }
        return Viewed(
            header = header,
            standing = standing,
            source = if (primary != null) "primary" else "undo",
            backups = if (present.isEmpty()) "none" else present.joinToString(","),
        )
    }

    private suspend fun evaluateJs(webView: WebView, script: String): String? {
        val deferred = CompletableDeferred<String?>()
        val callback: ValueCallback<String?> = ValueCallback { deferred.complete(it) }
        webView.post { webView.evaluateJavascript(script, callback) }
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
            "Capture deferred: no Ethereal Farm save could be read. Last good snapshot was kept."
        private const val DECLINE_CALLBACK =
            "Capture deferred: the game did not finish saving. Last good snapshot was kept."

        internal fun etherealSaveSource(src: String): Boolean =
            src.length < 400 && src.contains("86400") && src.contains("a&&a(b)") && src.contains("%2")

        private val KEYS_JS =
            "[" + (listOf(EtherealFarmSave.PRIMARY) + EtherealFarmSave.BACKUPS + EtherealFarmProgress.KEY)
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
                " (document.title || '').indexOf('${EtherealFarmSave.TITLE_PREFIX}') >= 0; })()"

        internal val JS_READY =
            "(function(){" +
                " if (window.__hubStorageBootstrap) return false;" +
                " var prefix = window.localstorageNameHTML === '${EtherealFarmSave.PREFIX}';" +
                " var title = (document.title || '');" +
                " var named = prefix || title.indexOf('${EtherealFarmSave.TITLE_PREFIX}') >= 0;" +
                " if (!named) return false;" +
                " var computing = false;" +
                " var nodes = document.body ? document.body.querySelectorAll('div') : [];" +
                " for (var i = 0; i < nodes.length && i < 400; i++) {" +
                " var text = (nodes[i].innerText || '').replace(/\\s+/g, ' ').trim();" +
                " if (text.length > 24) continue;" +
                " if (text !== 'Computing' && text !== 'Computing Paused' && text.indexOf('Computing ') !== 0) continue;" +
                " var rect = nodes[i].getBoundingClientRect();" +
                " if (rect.width > 1 && rect.height > 1) { computing = true; break; }" +
                " }" +
                " if (computing && prefix) return true;" +
                " var button = document.getElementById('settings_button');" +
                " if (!button) return false;" +
                " var buttonBox = button.getBoundingClientRect();" +
                " if (!(buttonBox.width > 1 && buttonBox.height > 1)) return false;" +
                " var cells = document.querySelectorAll('canvas, [role=\"cell\"], .pixelated');" +
                " for (var c = 0; c < cells.length; c++) {" +
                " var box = cells[c].getBoundingClientRect();" +
                " if (box.width > 1 && box.height > 1) return true;" +
                " }" +
                " return false;" +
                "})()"

        internal val JS_BOOT_OBSERVER =
            "(function(){" +
                " var value = null;" +
                " var readable = false;" +
                " try {" +
                " value = window.localStorage.getItem('${EtherealFarmSave.PRIMARY}');" +
                " readable = true;" +
                " } catch (e) {}" +
                " window.__hubEfBoot = {" +
                " seen: readable," +
                " hadPrimary: value != null && value !== ''," +
                " primary: value" +
                " };" +
                "})();"

        private val JS_SHA256 =
            "function sha256(ascii){" +
                "function rightRotate(value,amount){return (value>>>amount)|(value<<(32-amount));}" +
                "var maxWord=Math.pow(2,32),i,j,result='',words=[],asciiBitLength=ascii.length*8,hash=[],k=[],primeCounter=0,isComposite={};" +
                "for(var candidate=2;primeCounter<64;candidate++){" +
                "if(!isComposite[candidate]){" +
                "for(i=0;i<313;i+=candidate)isComposite[i]=candidate;" +
                "hash[primeCounter]=(Math.pow(candidate,0.5)*maxWord)|0;" +
                "k[primeCounter++]=(Math.pow(candidate,1/3)*maxWord)|0;}}" +
                "ascii+='\\x80';" +
                "while(ascii.length%64-56)ascii+='\\x00';" +
                "for(i=0;i<ascii.length;i++){" +
                "j=ascii.charCodeAt(i);if(j>>8)return '';" +
                "words[i>>2]|=j<<((3-i)%4)*8;}" +
                "words[words.length]=((asciiBitLength/maxWord)|0);" +
                "words[words.length]=asciiBitLength;" +
                "for(j=0;j<words.length;){" +
                "var w=words.slice(j,j+=16),oldHash=hash;hash=hash.slice(0,8);" +
                "for(i=0;i<64;i++){" +
                "var w15=w[i-15],w2=w[i-2],a=hash[0],e=hash[4];" +
                "var temp1=hash[7]+(rightRotate(e,6)^rightRotate(e,11)^rightRotate(e,25))+((e&hash[5])^((~e)&hash[6]))+k[i]+" +
                "(w[i]=(i<16)?w[i]:(w[i-16]+(rightRotate(w15,7)^rightRotate(w15,18)^(w15>>>3))+w[i-7]+" +
                "(rightRotate(w2,17)^rightRotate(w2,19)^(w2>>>10)))|0);" +
                "var temp2=(rightRotate(a,2)^rightRotate(a,13)^rightRotate(a,22))+((a&hash[1])^(a&hash[2])^(hash[1]&hash[2]));" +
                "hash=[(temp1+temp2)|0].concat(hash);hash[4]=(hash[4]+temp1)|0;}" +
                "for(i=0;i<8;i++)hash[i]=(hash[i]+oldHash[i])|0;}" +
                "for(i=0;i<8;i++){for(j=3;j+1;j--){var b=(hash[i]>>(j*8))&255;result+=((b<16)?'0':'')+b.toString(16);}}" +
                "return result;}"

        internal fun jsSlotFingerprint(): String =
            "(function(){" +
                JS_SHA256 +
                " var names = $KEYS_JS;" +
                " var parts = [];" +
                " for (var i = 0; i < names.length; i++) {" +
                " var value = null;" +
                " try { value = window.localStorage.getItem(names[i]); } catch (e) {}" +
                " if (value == null || value === '') { parts.push(names[i] + '=absent'); continue; }" +
                " parts.push(names[i] + '=' + value.length + '/' + sha256(value).slice(0, 12));" +
                " }" +
                " return parts.join(' ');" +
                "})()"

        internal val JS_LOAD_EVIDENCE =
            "(function(){" +
                " try {" +
                " $JS_READ" +
                " var keys = readKeys();" +
                " var boot = window.__hubEfBoot || null;" +
                " var current = null;" +
                " try { current = window.localStorage.getItem('${EtherealFarmSave.PRIMARY}'); } catch (e) {}" +
                " var computing = false;" +
                " var loadingFailed = false;" +
                " var nodes = document.body ? document.body.querySelectorAll('div') : [];" +
                " for (var i = 0; i < nodes.length && i < 400; i++) {" +
                " var text = (nodes[i].innerText || '').replace(/\\s+/g, ' ').trim();" +
                " var rect = nodes[i].getBoundingClientRect();" +
                " if (!(rect.width > 1 && rect.height > 1)) continue;" +
                " if (text.length <= 24 && (text === 'Computing' || text === 'Computing Paused' || text.indexOf('Computing ') === 0)) computing = true;" +
                " if (text.indexOf('Loading failed') !== -1) loadingFailed = true;" +
                " }" +
                " keys.prefix = window.localstorageNameHTML || '';" +
                " keys.title = document.title || '';" +
                " keys.bootSeen = !!(boot && boot.seen);" +
                " keys.hadPrimary = boot ? boot.hadPrimary : null;" +
                " keys.current = current;" +
                " keys.computing = computing;" +
                " keys.loadingFailed = loadingFailed;" +
                " return JSON.stringify(keys);" +
                " } catch (e) { return JSON.stringify({error:'storage'}); }" +
                "})()"

        internal val JS_CAPTURE =
            "(function(){" +
                " try {" +
                " function persisted(reason, extra) {" +
                " $JS_READ" +
                " var keys = readKeys();" +
                " var primary = keys['${EtherealFarmSave.PRIMARY}'] || '';" +
                " var out = extra || {};" +
                " if (primary.indexOf('EF') !== 0) {" +
                " out.deferred = true; out.ok = false; out.reason = reason || 'nosave';" +
                " return JSON.stringify(out);" +
                " }" +
                " out.ok = true; out.persistedOnly = true; out.deferred = false;" +
                " out.reason = reason || 'persisted'; out.keys = keys; out.method = out.method || 'persisted';" +
                " out.callback = out.callback || 'none';" +
                " out.primaryBefore = primary.length; out.primaryAfter = primary.length;" +
                " return JSON.stringify(out);" +
                " }" +
                " function sourceOf(fn) {" +
                " try { return Function.prototype.toString.call(fn); } catch (e) { return ''; }" +
                " }" +
                " function isSave(src) {" +
                " return src.length < 400 && src.indexOf('86400') !== -1 && src.indexOf('a&&a(b)') !== -1 && src.indexOf('%2') !== -1;" +
                " }" +
                " var info = {saveCount:0, method:'markers', callback:''};" +
                " if (window.localstorageNameHTML !== '${EtherealFarmSave.PREFIX}') return persisted('nosave', info);" +
                " var nodes = document.body ? document.body.querySelectorAll('div') : [];" +
                " for (var i = 0; i < nodes.length; i++) {" +
                " var node = nodes[i];" +
                " var text = (node.innerText || '').replace(/\\s+/g, ' ').trim();" +
                " if (text.length > 24) continue;" +
                " if (text !== 'Computing' && text !== 'Computing Paused' && text.indexOf('Computing ') !== 0) continue;" +
                " var rect = node.getBoundingClientRect();" +
                " if (rect.width > 1 && rect.height > 1) {" +
                " info.deferred = true; info.ok = false; info.reason = 'computing';" +
                " return JSON.stringify(info);" +
                " }" +
                " }" +
                " var names = Object.getOwnPropertyNames(window);" +
                " var saveFn = null;" +
                " for (var n = 0; n < names.length; n++) {" +
                " var fn;" +
                " try { fn = window[names[n]]; } catch (e) { continue; }" +
                " if (typeof fn !== 'function') continue;" +
                " if (isSave(sourceOf(fn))) { saveFn = fn; info.saveCount++; }" +
                " }" +
                " if (info.saveCount !== 1 || !saveFn) return persisted('persisted', info);" +
                " var beforeLen = 0;" +
                " try { beforeLen = (localStorage.getItem('${EtherealFarmSave.PRIMARY}') || '').length; } catch (e) {}" +
                " var cap = {done:false, payload:null};" +
                " window.__hubEfCapture = cap;" +
                " try { saveFn(function(payload){ cap.done = true; cap.payload = payload; }); }" +
                " catch (e) { return persisted('nosave', info); }" +
                " if (!cap.done) {" +
                " info.callback = 'pending'; info.pending = true; info.ok = false; info.primaryBefore = beforeLen;" +
                " return JSON.stringify(info);" +
                " }" +
                " info.callback = 'sync';" +
                " var stored = null;" +
                " try { stored = localStorage.getItem('${EtherealFarmSave.PRIMARY}'); } catch (e) {}" +
                " if (typeof cap.payload !== 'string' || cap.payload.indexOf('EF') !== 0 || cap.payload !== stored) {" +
                " return persisted('payload-mismatch', info);" +
                " }" +
                " $JS_READ" +
                " return JSON.stringify({ok:true, persistedOnly:false, deferred:false, reason:'', keys:readKeys()," +
                " saveCount:info.saveCount, method:'markers', callback:'sync'," +
                " primaryBefore:beforeLen, primaryAfter:(stored || '').length});" +
                " } catch (e) { return JSON.stringify({deferred:true, ok:false, reason:'nosave', method:'markers'}); }" +
                "})()"

        internal val JS_PERSISTED_READ =
            "(function(){" +
                " try {" +
                " $JS_READ" +
                " var keys = readKeys();" +
                " var primary = keys['${EtherealFarmSave.PRIMARY}'] || '';" +
                " if (primary.indexOf('EF') !== 0) return JSON.stringify({ok:false, deferred:true, reason:'nosave'});" +
                " return JSON.stringify({ok:true, persistedOnly:true, deferred:false, reason:'persisted'," +
                " keys:keys, callback:'timeout', method:'persisted', primaryBefore:primary.length, primaryAfter:primary.length});" +
                " } catch (e) { return JSON.stringify({ok:false, deferred:true, reason:'nosave'}); }" +
                "})()"

        internal val JS_CAPTURE_STATUS =
            "(function(){" +
                " try {" +
                " var cap = window.__hubEfCapture;" +
                " if (!cap || !cap.done) return JSON.stringify({pending:true, ok:false, callback:'pending'});" +
                " var stored = null;" +
                " try { stored = localStorage.getItem('${EtherealFarmSave.PRIMARY}'); } catch (e) {}" +
                " if (typeof cap.payload !== 'string' || cap.payload.indexOf('EF') !== 0 || cap.payload !== stored) {" +
                " $JS_READ" +
                " var keys = readKeys();" +
                " return JSON.stringify({ok:true, persistedOnly:true, deferred:false, reason:'payload-mismatch'," +
                " keys:keys, callback:'mismatch', method:'persisted'});" +
                " }" +
                " $JS_READ" +
                " return JSON.stringify({ok:true, persistedOnly:false, pending:false, deferred:false, reason:''," +
                " keys:readKeys(), callback:'async', method:'markers'," +
                " primaryAfter:(stored || '').length});" +
                " } catch (e) { return JSON.stringify({deferred:true, ok:false, reason:'nosave'}); }" +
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
    }
}
