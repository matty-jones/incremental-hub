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
 * bundle does not publish `saveNow` or `state`. Automatic capture calls the
 * save function by its source shape and never opens the menu. Undo is a
 * resume candidate only when the primary key is absent. Daily, success,
 * previous-version, and recover keys are restored and not ranked.
 * `ef_hub_progress` is Hub's measurement of the live counters and is not a
 * game key.
 *
 * Time catch-up is `update()` reading `state.prevtime`. Hub does not call
 * a second offline function.
 */
class EtherealFarmAdapter : GameAdapter {
    override val adapterId: String = "ethereal-farm-adapter"
    override val adapterVersion: String = "1.2.0"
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
        val manual = purpose == CapturePurpose.MANUAL
        val started = evaluateCapture(webView, jsCapture(manual)) ?: return null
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
        val progress = json.optJSONObject("progress")
        val primary = keys.optString(EtherealFarmSave.PRIMARY)
        if (!json.optBoolean("persistedOnly") && progress != null && primary.isNotEmpty()) {
            progress.put("v", 2)
            progress.put("sha256", PayloadDigest.sha256(primary))
            val literal = JSONObject.quote(progress.toString())
            withTimeoutOrNull(2_000L) {
                evaluateJs(webView, "localStorage.setItem('${EtherealFarmProgress.KEY}', $literal); 'ok'")
            }
            keys.put(EtherealFarmProgress.KEY, progress.toString())
        }
        val bundle = acceptedBundle(keys) ?: return null
        if (json.optBoolean("persistedOnly")) {
            decline = null
            return bundle
        }
        val encoded = SaveEnvelope.encode(bundle.slots)
        if (EtherealFarmProgress.record(encoded).measured) {
            decline = null
            return bundle
        }
        decline = declineFor("unmeasured")
        return null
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
            "guardCount=${json.optInt("guardCount", -1)} guardInvoked=${json.optBoolean("guardInvoked")} " +
            "guardResult=${json.opt("guardResult")} method=${json.optString("method")} " +
            "callback=${json.optString("callback")} persistedOnly=${json.optBoolean("persistedOnly")} " +
            "reason=${json.optString("reason")} primaryBefore=$before primaryAfter=$after"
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
            (if (measured == null) "" else " $measured")
        return SaveSummary(viewed.standing, viewed.header.version, detail, payload.length)
    }

    override fun compare(livePayload: String?, storedPayload: String?): SaveComparison =
        EtherealFarmProgress.compare(livePayload, storedPayload)

    override fun classifyProgress(candidate: String?, reference: String?): ProgressionClass =
        EtherealFarmProgress.classify(candidate, reference)

    override suspend fun confirmNativeLoad(webView: WebView, intendedPayload: String?): RuntimeVerdict {
        val decision = readRuntime(webView, intendedPayload)
        lastRuntimeDecision = decision
        return decision.verdict
    }

    override suspend fun runtimeVerdict(webView: WebView, importedPayload: String): RuntimeVerdict =
        confirmNativeLoad(webView, importedPayload)

    private suspend fun readRuntime(
        webView: WebView,
        intendedPayload: String?,
    ): RuntimeDecision {
        val expected = EtherealFarmProgress.describe(intendedPayload) ?: "none"
        if (EtherealFarmProgress.intendedPrimary(intendedPayload) == null) {
            return EtherealFarmProgress.verifyRuntime(
                intendedPayload,
                EtherealFarmProgress.RuntimeObservation(
                    saveFound = false,
                    stateFound = false,
                    computing = false,
                    recovery = false,
                    memory = EtherealFarmProgress.RuntimeMemory(),
                    primarySha256 = null,
                    decoded = null,
                    decoderCount = 0,
                ),
            )
        }
        val raw = try {
            withTimeoutOrNull(5_000L) {
                evaluateJs(webView, jsRuntimeProbe(EtherealFarmProgress.intendedPrimary(intendedPayload)))
            }
        } catch (e: Exception) {
            return deferredDecision("exception", expected, e.javaClass.simpleName)
        } ?: return deferredDecision("timeout", expected, "timeout")
        val text = unwrapJsResult(raw) ?: return deferredDecision("unreadable", expected, "unreadable")
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return deferredDecision("unreadable", expected, "unreadable")
        }
        return EtherealFarmProgress.verifyRuntime(intendedPayload, observationOf(json))
    }

    private fun deferredDecision(
        reason: String,
        expected: String,
        actual: String,
    ): RuntimeDecision {
        return EtherealFarmProgress.verifyRuntime(
            null,
            EtherealFarmProgress.RuntimeObservation(
                saveFound = false,
                stateFound = false,
                computing = false,
                recovery = false,
                memory = EtherealFarmProgress.RuntimeMemory(),
                primarySha256 = null,
                decoded = null,
                decoderCount = 0,
            ),
        ).let { fresh ->
            fresh.copy(verdict = RuntimeVerdict.DEFERRED, reason = reason, expected = expected, actual = actual)
        }
    }

    private fun observationOf(json: JSONObject): EtherealFarmProgress.RuntimeObservation {
        val slots = json.optJSONArray("slots")
        val slotText = buildString {
            if (slots == null) return@buildString
            for (index in 0 until slots.length()) {
                val row = slots.optJSONObject(index) ?: continue
                if (isNotEmpty()) append(' ')
                append(row.optString("name"))
                append('=')
                if (row.optBoolean("absent")) {
                    append("absent")
                } else {
                    append(row.optInt("length"))
                    append('/')
                    append(row.optString("sha256").take(12))
                }
            }
        }
        val dropped = json.optJSONArray("dropped")?.length() ?: json.optInt("dropped", 0)
        return EtherealFarmProgress.RuntimeObservation(
            saveFound = json.optBoolean("saveFound"),
            stateFound = json.optBoolean("stateFound"),
            computing = json.optBoolean("computing"),
            recovery = json.optBoolean("recovery"),
            memory = memoryOf(json.optJSONObject("memory")),
            primarySha256 = json.optString("primarySha256").ifBlank { null },
            decoded = json.optJSONObject("decoded")?.let(::memoryOf),
            decoderCount = json.optInt("decoderCount"),
            slots = slotText,
            droppedWrites = dropped,
        )
    }

    private fun memoryOf(json: JSONObject?): EtherealFarmProgress.RuntimeMemory {
        if (json == null) return EtherealFarmProgress.RuntimeMemory()
        return EtherealFarmProgress.RuntimeMemory(
            start = decimalField(json, "start"),
            ticks = tickField(json, "ticks"),
            runtime = decimalField(json, "runtime"),
            tree = decimalField(json, "tree"),
            tree2 = decimalField(json, "tree2"),
            planted = decimalField(json, "planted"),
            resets = decimalField(json, "resets"),
            paused = if (json.has("paused")) json.optBoolean("paused") else null,
        )
    }

    private fun decimalField(json: JSONObject, name: String): java.math.BigDecimal? {
        val raw = json.optString(name, "")
        if (raw.isBlank()) return null
        return try {
            java.math.BigDecimal(raw).takeIf { it.signum() >= 0 }
        } catch (_: Exception) {
            null
        }
    }

    private fun tickField(json: JSONObject, name: String): java.math.BigInteger? {
        val raw = json.optString(name, "")
        if (raw.isBlank() || raw.any { it == 'e' || it == 'E' || it == '.' }) return null
        return raw.toBigIntegerOrNull()?.takeIf { it.signum() >= 0 }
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
        val names = listOf(EtherealFarmSave.PRIMARY) +
            EtherealFarmSave.BACKUPS +
            EtherealFarmProgress.KEY
        return SaveBundle(names.map { name -> StorageSlot(name, storedValue(json, name)) })
    }

    private fun declineFor(reason: String): String = when (reason) {
        "computing" -> DECLINE_COMPUTING
        "dialog" -> DECLINE_DIALOG
        "protected" -> DECLINE_PROTECTED
        "nosave" -> DECLINE_NO_SAVE
        "unmeasured" -> DECLINE_UNMEASURED
        "predicate-missing" -> DECLINE_PREDICATE_MISSING
        "predicate-ambiguous" -> DECLINE_PREDICATE_AMBIGUOUS
        "predicate-error" -> DECLINE_PREDICATE_ERROR
        "callback-timeout" -> DECLINE_CALLBACK
        "payload-mismatch" -> DECLINE_MISMATCH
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
        private const val DECLINE_DIALOG =
            "Capture deferred: a configuration dialog is changing the save. Last good snapshot was kept."
        private const val DECLINE_PROTECTED =
            "Capture deferred: the game is protecting this save. Last good snapshot was kept."
        private const val DECLINE_NO_SAVE =
            "Capture deferred: the game's save function is missing. Last good snapshot was kept."
        private const val DECLINE_UNMEASURED =
            "Capture deferred: Hub cannot measure this save's progress. Last good snapshot was kept."
        private const val DECLINE_PREDICATE_MISSING =
            "Capture deferred: the automatic-save check could not be found. Last good snapshot was kept."
        private const val DECLINE_PREDICATE_AMBIGUOUS =
            "Capture deferred: the automatic-save check was ambiguous. Last good snapshot was kept."
        private const val DECLINE_PREDICATE_ERROR =
            "Capture deferred: the automatic-save check failed. Last good snapshot was kept."
        private const val DECLINE_CALLBACK =
            "Capture deferred: the game did not finish saving. Last good snapshot was kept."
        private const val DECLINE_MISMATCH =
            "Capture deferred: the save did not match the stored copy. Last good snapshot was kept."

        internal fun etherealSaveSource(src: String): Boolean =
            src.length < 400 && src.contains("86400") && src.contains("a&&a(b)") && src.contains("%2")

        internal fun etherealGuardSource(src: String): Boolean {
            if (src.length > 180) return false
            if (!GUARD_HEADER.containsMatchIn(src)) return false
            if (src.split(">0").size - 1 != 6) return false
            if (!src.contains("||")) return false
            return src.contains("?!0:!1") || src.contains("?true:false")
        }

        private val GUARD_HEADER = Regex("^function\\s+\\w+\\(\\)")

        /**
         * Production bundle `minified.js?v=20261108`, v0.18.5, numeric version 525445.
         * SHA-256 of that file. The two function bodies are the contract markers,
         * not a copy of the game.
         */
        /**
         * `decState` in `minified.js?v=20261108`. The size check is unique in that
         * bundle. A renamed compiler output simply finds no decoder and uses the
         * legacy comparison instead of calling an unrelated function.
         */
        internal const val BUNDLE_DECODE = "length>1E7)return mN(10)"

        internal const val BUNDLE_SHA256 = "31d92bf630dde8dfe79dac762b58ee24564a1ad930b6ba86ee44312bfbf1be5f"
        internal const val BUNDLE_SAVE =
            "function SN(a){DN(E,function(b){m.Cg(b,hm);if(!FY){var d=m.getTime();if(d>EY+86400){var e=Math.floor(d/86400)%2;e==0&&m.Cg(b,mm);e==1&&m.Cg(b,nm);EY=d}}a&&a(b)})}"
        internal const val BUNDLE_GUARD =
            "function MZ(){return \$N?E.zj>0:E.sa>0||E.Ve>0||E.bi>0||E.ci>0||E.wj>0?!0:!1}"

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

        internal fun bootScript(holdWrites: Boolean): String {
            val hold = if (holdWrites) "true" else "false"
            val fence = if (!holdWrites) {
                ""
            } else {
                " if (!window.__hubEfGuarded) {" +
                    " window.__hubEfGuarded = true;" +
                    " window.__hubEfHold = $hold;" +
                    " var dropped = [];" +
                    " window.__hubEfStorage = {dropped: dropped};" +
                    " var real = window.localStorage;" +
                    " function note(op, key, value) {" +
                    " var text = value == null ? '' : String(value);" +
                    " dropped.push({op: op, key: String(key).slice(0, 64), length: text.length, sha256: sha256(text)});" +
                    " if (dropped.length > 12) dropped.shift();" +
                    " }" +
                    " var proxy = new Proxy(real, {" +
                    " get: function(target, prop) {" +
                    " if (prop === 'setItem') return function(k, v) {" +
                    " if (window.__hubEfHold) { note('set', k, v); return; }" +
                    " return target.setItem(k, v); };" +
                    " if (prop === 'removeItem') return function(k) {" +
                    " if (window.__hubEfHold) { note('remove', k, ''); return; }" +
                    " return target.removeItem(k); };" +
                    " if (prop === 'clear') return function() {" +
                    " if (window.__hubEfHold) { note('clear', '*', ''); return; }" +
                    " return target.clear(); };" +
                    " var value = target[prop];" +
                    " return typeof value === 'function' ? value.bind(target) : value;" +
                    " }," +
                    " set: function(target, prop, value) {" +
                    " if (window.__hubEfHold) { note('assign', prop, value); return true; }" +
                    " target[prop] = value; return true;" +
                    " }" +
                    " });" +
                    " try {" +
                    " Object.defineProperty(window, 'localStorage', {configurable: true, get: function() { return proxy; }});" +
                    " } catch (e) { try { window.localStorage = proxy; } catch (e2) {} }" +
                    " }"
            }
            return "(function(){" +
                JS_SHA256 +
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
                fence +
                "})();"
        }

        internal val JS_BOOT_OBSERVER: String
            get() = bootScript(holdWrites = false)

        internal val JS_RELEASE_WRITES =
            "(function(){ try { window.__hubEfHold = false; return 'released'; } catch (e) { return 'error'; } })()"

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

        internal fun jsRuntimeProbe(intendedPrimary: String?): String {
            val quoted = JSONObject.quote(intendedPrimary ?: "")
            return "(function(){" +
                " try {" +
                JS_SHA256 +
                " var intended = $quoted;" +
                " function sourceOf(fn) {" +
                " try { return Function.prototype.toString.call(fn); } catch (e) { return ''; }" +
                " }" +
                " function isSave(src) {" +
                " return src.length < 400 && src.indexOf('86400') !== -1 && src.indexOf('a&&a(b)') !== -1 && src.indexOf('%2') !== -1;" +
                " }" +
                " function num(value) {" +
                " if (typeof value !== 'number' || !isFinite(value)) return null;" +
                " var rendered = String(value);" +
                " if (rendered.indexOf('e') !== -1 || rendered.indexOf('E') !== -1) return null;" +
                " return rendered;" +
                " }" +
                " function readCounters(state) {" +
                " if (!state) return null;" +
                " return {start:num(state.Vc), ticks:num(state.Pk), runtime:num(state.Af)," +
                " tree:num(state.D), tree2:num(state.W), planted:num(state.ci), resets:num(state.sa)," +
                " paused:state.paused === true};" +
                " }" +
                " var names = Object.getOwnPropertyNames(window);" +
                " var saveFn = null;" +
                " var saveCount = 0;" +
                " var decoderFn = null;" +
                " var decoderCount = 0;" +
                " for (var n = 0; n < names.length; n++) {" +
                " var fn;" +
                " try { fn = window[names[n]]; } catch (e) { continue; }" +
                " if (typeof fn !== 'function') continue;" +
                " var src = sourceOf(fn);" +
                " if (isSave(src)) { saveFn = fn; saveCount++; }" +
                " if (src.indexOf('${BUNDLE_DECODE}') !== -1) { decoderFn = fn; decoderCount++; }" +
                " }" +
                " var state = null;" +
                " if (saveCount === 1 && saveFn) {" +
                " var saveSource = sourceOf(saveFn);" +
                " var stateMatch = saveSource.match(/^function\\s+\\w+\\(\\w+\\)\\{\\w+\\((\\w+),/);" +
                " state = stateMatch && window[stateMatch[1]];" +
                " }" +
                " var memory = readCounters(state);" +
                " var decoded = null;" +
                " if (decoderCount === 1 && decoderFn && intended) {" +
                " try { decoded = readCounters(decoderFn(intended)); } catch (e) { decoded = null; }" +
                " }" +
                " var computing = false;" +
                " var nodes = document.body ? document.body.querySelectorAll('div') : [];" +
                " for (var i = 0; i < nodes.length && i < 400; i++) {" +
                " var text = (nodes[i].innerText || '').replace(/\\s+/g, ' ').trim();" +
                " if (text.length > 24) continue;" +
                " if (text !== 'Computing' && text !== 'Computing Paused' && text.indexOf('Computing ') !== 0) continue;" +
                " var rect = nodes[i].getBoundingClientRect();" +
                " if (rect.width > 1 && rect.height > 1) { computing = true; break; }" +
                " }" +
                " var recovery = false;" +
                " for (var r = 0; r < nodes.length && r < 400; r++) {" +
                " var line = (nodes[r].innerText || '').replace(/\\s+/g, ' ').trim();" +
                " if (line.indexOf('Loading failed') === -1) continue;" +
                " var box = nodes[r].getBoundingClientRect();" +
                " if (box.width > 1 && box.height > 1) { recovery = true; break; }" +
                " }" +
                " var keyNames = $KEYS_JS;" +
                " var slots = [];" +
                " var primarySha = '';" +
                " var primaryLength = 0;" +
                " for (var k = 0; k < keyNames.length; k++) {" +
                " var stored = null;" +
                " try { stored = window.localStorage.getItem(keyNames[k]); } catch (e) {}" +
                " if (stored == null || stored === '') { slots.push({name: keyNames[k], absent: true}); continue; }" +
                " var digest = sha256(stored);" +
                " slots.push({name: keyNames[k], absent: false, length: stored.length, sha256: digest});" +
                " if (keyNames[k] === '${EtherealFarmSave.PRIMARY}') { primarySha = digest; primaryLength = stored.length; }" +
                " }" +
                " var dropped = (window.__hubEfStorage && window.__hubEfStorage.dropped) || [];" +
                " var droppedBrief = [];" +
                " for (var d = 0; d < dropped.length && d < 8; d++) {" +
                " droppedBrief.push({op: dropped[d].op, key: dropped[d].key, length: dropped[d].length, sha256: dropped[d].sha256});" +
                " }" +
                " return JSON.stringify({saveFound: saveCount === 1, stateFound: !!(memory && memory.start != null && memory.ticks != null)," +
                " computing: computing, recovery: recovery, memory: memory, decoded: decoded, decoderCount: decoderCount," +
                " primarySha256: primarySha, primaryLength: primaryLength, slots: slots, dropped: droppedBrief});" +
                " } catch (e) {" +
                " return JSON.stringify({saveFound:false,stateFound:false,computing:false,recovery:false,decoderCount:0,slots:[],dropped:[]});" +
                " }" +
                "})()"
        }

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

        internal val JS_BOOT_READ =
            "(function(){" +
                " try {" +
                " var boot = window.__hubEfBoot || null;" +
                " var current = null;" +
                " try { current = window.localStorage.getItem('${EtherealFarmSave.PRIMARY}'); } catch (e) {}" +
                " return JSON.stringify({" +
                " seen: !!(boot && boot.seen)," +
                " hadPrimary: boot ? boot.hadPrimary : null," +
                " primary: boot ? boot.primary : null," +
                " current: current" +
                " });" +
                " } catch (e) {" +
                " return JSON.stringify({seen:false,hadPrimary:null,primary:null,current:null});" +
                " }" +
                "})()"

        internal val JS_CAPTURE = jsCapture(manual = false)

        internal fun jsCapture(manual: Boolean): String =
            "(function(){" +
                " try {" +
                " var manual = ${if (manual) "true" else "false"};" +
                " function decline(reason, extra) {" +
                " var out = extra || {};" +
                " out.deferred = true; out.ok = false; out.reason = reason; out.method = 'markers';" +
                " return JSON.stringify(out);" +
                " }" +
                " function sourceOf(fn) {" +
                " try { return Function.prototype.toString.call(fn); } catch (e) { return ''; }" +
                " }" +
                " function isSave(src) {" +
                " return src.length < 400 && src.indexOf('86400') !== -1 && src.indexOf('a&&a(b)') !== -1 && src.indexOf('%2') !== -1;" +
                " }" +
                " function isGuard(src) {" +
                " if (src.length > 180) return false;" +
                " if (!/^function\\s+\\w+\\(\\)/.test(src)) return false;" +
                " if (src.split('>0').length - 1 !== 6) return false;" +
                " if (src.indexOf('||') === -1) return false;" +
                " return src.indexOf('?!0:!1') !== -1 || src.indexOf('?true:false') !== -1;" +
                " }" +
                " var info = {saveCount:0, guardCount:0, guardInvoked:false, guardResult:null, method:'markers', callback:''};" +
                " if (window.localstorageNameHTML !== '${EtherealFarmSave.PREFIX}') return decline('nosave', info);" +
                " if (document.title !== '${EtherealFarmSave.TITLE}') return decline('unmeasured', info);" +
                " var nodes = document.body ? document.body.querySelectorAll('div') : [];" +
                " for (var i = 0; i < nodes.length; i++) {" +
                " var node = nodes[i];" +
                " var text = (node.innerText || '').replace(/\\s+/g, ' ').trim();" +
                " if (text.length > 24) continue;" +
                " if (text !== 'Computing' && text !== 'Computing Paused' && text.indexOf('Computing ') !== 0) continue;" +
                " var rect = node.getBoundingClientRect();" +
                " if (rect.width > 1 && rect.height > 1) return decline('computing', info);" +
                " }" +
                " var dialogs = window.Ya;" +
                " if (!dialogs || typeof dialogs.length !== 'number') return decline('dialog', info);" +
                " for (var d = 0; d < dialogs.length; d++) {" +
                " var close = dialogs[d] && dialogs[d].onclose;" +
                " if (typeof close !== 'function') continue;" +
                " var closeSource = sourceOf(close);" +
                " if (closeSource.indexOf('.done=') !== -1 && closeSource.indexOf('.Kp=') !== -1) return decline('dialog', info);" +
                " }" +
                " var names = Object.getOwnPropertyNames(window);" +
                " var saveFn = null;" +
                " var guardFn = null;" +
                " for (var n = 0; n < names.length; n++) {" +
                " var fn;" +
                " try { fn = window[names[n]]; } catch (e) { continue; }" +
                " if (typeof fn !== 'function') continue;" +
                " var src = sourceOf(fn);" +
                " if (isSave(src)) { saveFn = fn; info.saveCount++; }" +
                " if (isGuard(src)) { guardFn = fn; info.guardCount++; }" +
                " }" +
                " function readStored() {" +
                " $JS_READ" +
                " var keys = readKeys();" +
                " var before = 0;" +
                " try { before = (localStorage.getItem('${EtherealFarmSave.PRIMARY}') || '').length; } catch (e) {}" +
                " return JSON.stringify({ok:true, persistedOnly:true, deferred:false, reason:'persisted', keys:keys," +
                " saveCount:info.saveCount, guardCount:info.guardCount, guardInvoked:info.guardInvoked," +
                " guardResult:info.guardResult, method:'markers', callback:'none', primaryBefore:before, primaryAfter:before});" +
                " }" +
                " if (info.saveCount !== 1 || !saveFn) return readStored();" +
                " if (!manual) {" +
                " if (info.guardCount === 0) return decline('predicate-missing', info);" +
                " if (info.guardCount !== 1) return decline('predicate-ambiguous', info);" +
                " info.guardInvoked = true;" +
                " try { info.guardResult = guardFn() === true; } catch (e) { return decline('predicate-error', info); }" +
                " if (info.guardResult !== true) return decline('protected', info);" +
                " }" +
                " var saveSource = sourceOf(saveFn);" +
                " var stateMatch = saveSource.match(/^function\\s+\\w+\\(\\w+\\)\\{\\w+\\((\\w+),/);" +
                " var state = stateMatch && window[stateMatch[1]];" +
                " if (!state) return decline('unmeasured', info);" +
                " function num(value) {" +
                " if (typeof value !== 'number' || !isFinite(value)) return null;" +
                " var rendered = String(value);" +
                " if (rendered.indexOf('e') !== -1 || rendered.indexOf('E') !== -1) return null;" +
                " return rendered;" +
                " }" +
                " function readProgress() {" +
                " return {v:2, start:num(state.Vc), ticks:num(state.Pk), runtime:num(state.Af)," +
                " tree:num(state.D), tree2:num(state.W), planted:num(state.ci), resets:num(state.sa)," +
                " paused:state.paused === true};" +
                " }" +
                " var beforeProgress = readProgress();" +
                " if (beforeProgress.start == null || beforeProgress.ticks == null) return decline('unmeasured', info);" +
                " var beforeLen = 0;" +
                " try { beforeLen = (localStorage.getItem('${EtherealFarmSave.PRIMARY}') || '').length; } catch (e) {}" +
                " var cap = {done:false, payload:null, error:null};" +
                " window.__hubEfCapture = cap;" +
                " try { saveFn(function(payload){ cap.done = true; cap.payload = payload; cap.progress = readProgress(); }); }" +
                " catch (e) { return decline('nosave', info); }" +
                " if (!cap.done) {" +
                " info.callback = 'pending';" +
                " info.pending = true; info.ok = false; info.primaryBefore = beforeLen;" +
                " return JSON.stringify(info);" +
                " }" +
                " info.callback = 'sync';" +
                " var afterLen = 0;" +
                " var stored = null;" +
                " try { stored = localStorage.getItem('${EtherealFarmSave.PRIMARY}'); afterLen = (stored || '').length; } catch (e) {}" +
                " if (typeof cap.payload !== 'string' || cap.payload.indexOf('EF') !== 0 || cap.payload !== stored) {" +
                " return readStored();" +
                " }" +
                " var after = readProgress();" +
                " if (after.start == null || after.ticks == null) return decline('unmeasured', info);" +
                " $JS_READ" +
                " return JSON.stringify({ok:true, persistedOnly:false, deferred:false, reason:'', keys:readKeys()," +
                " progress:after, saveCount:info.saveCount, guardCount:info.guardCount, guardInvoked:info.guardInvoked," +
                " guardResult:info.guardResult, method:'markers', callback:'sync', primaryBefore:beforeLen, primaryAfter:afterLen});" +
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
                " keys:keys, callback:'timeout', method:'markers', primaryBefore:primary.length, primaryAfter:primary.length});" +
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
                " keys:keys, callback:'mismatch', method:'markers'});" +
                " }" +
                " $JS_READ" +
                " return JSON.stringify({ok:true, persistedOnly:false, pending:false, deferred:false, reason:''," +
                " keys:readKeys(), progress:cap.progress || null, callback:'async', method:'markers'," +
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
