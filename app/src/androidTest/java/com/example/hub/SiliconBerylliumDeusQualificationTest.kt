package com.example.hub

import android.os.ParcelFileDescriptor
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.hub.games.EnvelopeDecode
import com.example.hub.games.PayloadDigest
import com.example.hub.games.PeekOutcome
import com.example.hub.games.QualificationResult
import com.example.hub.games.RuntimeVerdict
import com.example.hub.games.SaveEnvelope
import com.example.hub.games.SiliconBerylliumDeusAdapter
import com.example.hub.games.SiliconBerylliumDeusLayout
import com.example.hub.games.SiliconBerylliumDeusSave
import com.example.hub.session.DocumentPhase
import com.example.hub.session.NavigationWatch
import com.example.hub.session.StorageBootstrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Disposable Silicon Beryllium Deus profile. Does not open `hub-game-*`
 * or `hub_database`. Records hashes and lengths, not save text.
 */
@RunWith(AndroidJUnit4::class)
class SiliconBerylliumDeusQualificationTest {
    private val blockedAnalytics = AtomicInteger(0)
    private val adapter = SiliconBerylliumDeusAdapter()
    private val ticket = QualificationResult(
        "silicon-beryllium-deus",
        "Silicon Beryllium Deus",
        emptyList(),
    )

    @Test
    fun liveSession() {
        val lines = ArrayList<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching { ProfileStore.getInstance().deleteProfile(PROFILE) }
            ProfileStore.getInstance().getOrCreateProfile(PROFILE)
        }
        try {
            runSession(lines)
        } finally {
            shell("cmd device_state state reset")
            deleteDisposable()
            writeReport(lines)
        }
        val text = lines.joinToString("\n")
        assertFalse(text, text.contains("=FAIL") || text.contains("=BLOCKED"))
    }

    private fun runSession(lines: ArrayList<String>) {
        ActivityScenario.launch(WebViewProbeActivity::class.java).use { scenario ->
            val finishes = AtomicInteger(0)
            val web = addWeb(scenario, finishes, PROFILE)
            val ready = waitReady(web, 120_000)
            val probe = json(eval(web, PROBE))
            val navigation = json(eval(web, NavigationWatch.PROBE))
            lines += "caseBlockedAnalytics=" + if (
                ready && blockedAnalytics.get() > 0 &&
                    (navigation.optJSONArray("resourceErrors")?.length() ?: 0) > 0
            ) "PASS" else "FAIL"
            lines += "blockedAnalytics=${blockedAnalytics.get()} resourceErrors=${navigation.optJSONArray("resourceErrors")?.length() ?: 0}"
            lines += "caseTitle=" + if (
                ready &&
                    probe.optBoolean("canvas") &&
                    probe.optBoolean("sibede") &&
                    probe.optBoolean("webgl")
            ) {
                "PASS"
            } else {
                "FAIL"
            }
            lines += "title=" + probe.optString("title")
            lines += "canvas=" + probe.optInt("cssW") + "x" + probe.optInt("cssH") +
                " buf=" + probe.optInt("bufW") + "x" + probe.optInt("bufH") +
                " view=" + probe.optInt("viewW") + "x" + probe.optInt("viewH")
            lines += "webgl=" + probe.optBoolean("webgl")
            lines += "sibede=" + probe.optBoolean("sibede")
            lines += "intro=" + probe.optBoolean("intro") + " power=" + probe.optBoolean("power")
            lines += "zoom=" + probe.optDouble("scale", Double.NaN)
            if (!ready) {
                lines += "caseSave=BLOCKED no-ready-game"
                return
            }
            val mouseBefore = json(eval(web, MOUSE))
            tapCentre(web)
            Thread.sleep(400)
            val mouseAfterTap = json(eval(web, MOUSE))
            val nativeTouch = mouseMoved(mouseBefore, mouseAfterTap)
            swipeCentre(web)
            Thread.sleep(400)
            val mouseAfterSwipe = json(eval(web, MOUSE))
            lines += "caseNativeTouch=" + if (nativeTouch) "SYNTHESIZED" else "NO_MOUSE"
            lines += "nativeTouchBefore=$mouseBefore after=$mouseAfterTap swipe=$mouseAfterSwipe"
            Thread.sleep(6_000)
            val captured = capture(web)
            val capturedOk = captured != null && valid(captured)
            lines += "caseSave=" + if (capturedOk) "PASS" else "FAIL"
            lines += "caseSaveHash=" + digest(captured)
            lines += "caseSaveSummary=" + summary(captured)
            lines += "caseEarly=" + if (capturedOk) "PASS" else "FAIL"
            val peeked = peek(web)
            lines += "caseRoundTrip=" + if (
                capturedOk && peeked is PeekOutcome.Value && primaryOf(peeked.payload) == primaryOf(captured)
            ) {
                "PASS"
            } else {
                "FAIL"
            }
            val invalid = envelope("""{"format":"nope"}""")
            lines += "caseInvalid=" + if (!valid(invalid)) "PASS" else "FAIL"
            val exported = primaryOf(captured)?.let { SiliconBerylliumDeusSave.encodeExport(it) }
            val decoded = exported?.let { SiliconBerylliumDeusSave.decodeExport(it) }
            lines += "caseNativeExport=" + if (decoded != null && decoded == primaryOf(captured)) "PASS" else "FAIL"
            val seedBefore = json(eval(web, RUNTIME)).optDouble("seed", Double.NaN)
            if (captured != null) {
                val replaced = runBlocking {
                    withContext(Dispatchers.Main) { adapter.replaceStoredSave(web, captured) }
                }
                reload(scenario, web)
                Thread.sleep(1_000)
                val restoredReady = waitReady(web, 90_000)
                val verdict = runBlocking {
                    withContext(Dispatchers.Main) { adapter.confirmNativeLoad(web, captured) }
                }
                val seedAfter = json(eval(web, RUNTIME)).optDouble("seed", Double.NaN)
                lines += "caseRestore=" + if (
                    replaced && restoredReady && verdict == RuntimeVerdict.ACCEPTED && seedBefore == seedAfter
                ) {
                    "PASS"
                } else {
                    "FAIL"
                }
                lines += "restore replaced=$replaced ready=$restoredReady verdict=$verdict"
            } else {
                lines += "caseRestore=BLOCKED no-save"
            }
            val layout = eval(web, SiliconBerylliumDeusLayout.injectionScript())
            val touch = json(eval(web, TOUCH_PROBE))
            waitReady(web, 30_000)
            eval(web, COUNT_MOUSE)
            val beforeBridge = json(eval(web, MOUSE))
            tapCentre(web)
            Thread.sleep(400)
            val afterBridge = json(eval(web, MOUSE))
            val downs = json(eval(web, MOUSE_COUNT)).optInt("down", -1)
            val bridgeMoved = afterBridge.optBoolean("over") && mouseMoved(beforeBridge, afterBridge)
            swipeCentre(web)
            Thread.sleep(400)
            val afterSwipe = json(eval(web, MOUSE))
            val dragMoved = mouseMoved(afterBridge, afterSwipe)
            holdCentre(web)
            val held = json(eval(web, MOUSE))
            lines += "caseTouch=" + if (
                layout.contains(SiliconBerylliumDeusLayout.MARKER) &&
                    touch.optBoolean("installed") &&
                    touch.optBoolean("canvas") &&
                    touch.optBoolean("pad") &&
                    bridgeMoved &&
                    dragMoved &&
                    downs in 1..2
            ) {
                "PASS"
            } else {
                "FAIL"
            }
            lines += "touch=$touch before=$beforeBridge after=$afterBridge swipe=$afterSwipe hold=$held downs=$downs"
            val overlay = json(eval(web, OVERLAY))
            lines += "caseOverlay=" + if (overlay.optInt("hub", 1) == 0 && overlay.optBoolean("canvas")) "PASS" else "FAIL"
            lines += "overlay=$overlay"
            val beforePausePeek = peek(web)
            val beforePause = primaryOf((beforePausePeek as? PeekOutcome.Value)?.payload)
            val seedPause = json(eval(web, RUNTIME)).optDouble("seed", Double.NaN)
            scenario.onActivity { web.onPause() }
            Thread.sleep(2_000)
            scenario.onActivity { web.onResume() }
            val resumed = waitReady(web, 30_000)
            val afterPausePeek = peek(web)
            val afterPause = primaryOf((afterPausePeek as? PeekOutcome.Value)?.payload)
            val seedResume = json(eval(web, RUNTIME)).optDouble("seed", Double.NaN)
            lines += "caseBackground=" + if (
                resumed &&
                    beforePause != null &&
                    afterPause != null &&
                    valid(afterPause) &&
                    seedPause == seedResume &&
                    seedPause.isFinite()
            ) {
                "PASS"
            } else {
                "FAIL"
            }
            lines += "background resumed=$resumed before=${beforePause != null} after=${afterPause != null} " +
                "hashSame=${beforePause == afterPause} seedSame=${seedPause == seedResume}"
            val unfolded = json(eval(web, PROBE))
            val beforeFold = primaryOf((peek(web) as? PeekOutcome.Value)?.payload).orEmpty()
            val seedFold = json(eval(web, RUNTIME)).optDouble("seed", Double.NaN)
            shell("cmd device_state state 0")
            waitSize("1080")
            waitInnerWidth(web, 380, 460)
            val folded = json(eval(web, PROBE))
            shell("cmd device_state state 2")
            waitSize("2208")
            waitInnerWidth(web, 780, 900)
            val opened = json(eval(web, PROBE))
            val afterFold = primaryOf((peek(web) as? PeekOutcome.Value)?.payload).orEmpty()
            val seedOpened = json(eval(web, RUNTIME)).optDouble("seed", Double.NaN)
            val foldChanged = folded.optInt("viewW") in 380..460 && opened.optInt("viewW") in 780..900
            lines += "caseFold=" + when {
                !foldChanged -> "FAIL"
                folded.optInt("cssW") > 0 &&
                    opened.optInt("cssW") > folded.optInt("cssW") &&
                    folded.optBoolean("sibede") &&
                    opened.optBoolean("sibede") &&
                    beforeFold.isNotEmpty() &&
                    afterFold.isNotEmpty() &&
                    valid(afterFold) &&
                    seedFold == seedOpened &&
                    seedFold.isFinite() -> "PASS"
                else -> "FAIL"
            }
            lines += "fold unfolded=${unfolded.optInt("cssW")}x${unfolded.optInt("cssH")} " +
                "folded=${folded.optInt("cssW")}x${folded.optInt("cssH")} " +
                "reopened=${opened.optInt("cssW")}x${opened.optInt("cssH")} " +
                "view=${unfolded.optInt("viewW")}->${folded.optInt("viewW")}->${opened.optInt("viewW")} " +
                "hashSame=${beforeFold == afterFold} seedSame=${seedFold == seedOpened}"
            lines += "caseZoom=" + if (
                unfolded.optDouble("scale", 0.0) in 0.9..1.1 &&
                    opened.optDouble("scale", 0.0) in 0.9..1.1 &&
                    opened.optInt("bufW") == 480 &&
                    opened.optInt("bufH") == 320
            ) {
                "PASS"
            } else {
                "FAIL"
            }
            val seedLive = json(eval(web, RUNTIME)).optDouble("seed", Double.NaN)
            scenario.onActivity {
                (web.parent as? ViewGroup)?.removeView(web)
                web.loadUrl("about:blank")
                web.destroy()
            }
            val revived = addWeb(scenario, AtomicInteger(0), PROFILE)
            val revivedReady = waitReady(revived, 90_000)
            val seedRevived = json(eval(revived, RUNTIME)).optDouble("seed", Double.NaN)
            lines += "caseProcess=" + if (revivedReady && seedLive == seedRevived && seedLive.isFinite()) "PASS" else "FAIL"
            lines += "process ready=$revivedReady seedSame=${seedLive == seedRevived}"
            scenario.onActivity {
                (revived.parent as? ViewGroup)?.removeView(revived)
                revived.loadUrl("about:blank")
                revived.destroy()
            }
            lines += "caseFreshRestore=" + restoreIntoFreshProfile(scenario, captured, seedLive)
            lines += "caseMissing=" + missingSave(scenario)
            lines += "caseBootstrap=" + bootstrapRoundTrip(scenario, captured)
            lines += "caseOffline=UNSUPPORTED"
        }
    }

    private fun capture(web: WebView): String? = runBlocking {
        withContext(Dispatchers.Main) { adapter.capture(web, ticket) }
    }

    private fun peek(web: WebView): PeekOutcome = runBlocking {
        withContext(Dispatchers.Main) { adapter.peekStorage(web) }
    }

    private fun valid(payload: String): Boolean = runBlocking { adapter.validate(payload) }

    private fun summary(payload: String?): String =
        if (payload == null) "none" else adapter.summarize(payload).detail

    private fun primaryOf(payload: String?): String? {
        if (payload == null) return null
        val decoded = SaveEnvelope.decode(payload, adapter.envelopePolicy())
        return (decoded as? EnvelopeDecode.Ok)?.bundle?.slot(SiliconBerylliumDeusSave.PRIMARY)?.value
    }

    private fun envelope(save: String): String =
        SaveEnvelope.encode(
            listOf(com.example.hub.games.StorageSlot(SiliconBerylliumDeusSave.PRIMARY, save)),
        )

    private fun digest(payload: String?): String {
        if (payload == null) return "absent"
        return "envelope=" + PayloadDigest.sha256(payload) +
            " primary=" + PayloadDigest.sha256OrAbsent(primaryOf(payload)) +
            " len=" + payload.length
    }

    private fun waitReady(web: WebView, timeoutMs: Long): Boolean = runBlocking {
        withContext(Dispatchers.Main) { adapter.awaitReady(web, timeoutMs) }
    }

    private fun addWeb(
        scenario: ActivityScenario<WebViewProbeActivity>,
        finishes: AtomicInteger,
        profile: String,
    ): WebView {
        val ref = AtomicReference<WebView>()
        val latch = CountDownLatch(1)
        scenario.onActivity { activity ->
            val web = WebView(activity)
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.useWideViewPort = true
            web.settings.loadWithOverviewMode = true
            web.settings.textZoom = 100
            WebViewCompat.setProfile(web, profile)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(
                    web, NavigationWatch.observerScript(1, "1t1"), setOf(SiliconBerylliumDeusSave.ORIGIN),
                )
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (!request.isForMainFrame && request.url.host == "static.cloudflareinsights.com") {
                        blockedAnalytics.incrementAndGet()
                        return WebResourceResponse(
                            "text/plain", "utf-8", 503, "Blocked in qualification",
                            emptyMap(), ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                    return null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    finishes.incrementAndGet()
                }
            }
            activity.findViewById<ViewGroup>(android.R.id.content).addView(
                web,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            web.loadUrl(URL)
            ref.set(web)
            latch.countDown()
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        return ref.get()
    }

    private fun reload(scenario: ActivityScenario<WebViewProbeActivity>, web: WebView) {
        scenario.onActivity { web.loadUrl(URL) }
    }

    private fun eval(web: WebView, script: String): String {
        val latch = CountDownLatch(1)
        val ref = AtomicReference("")
        web.post {
            web.evaluateJavascript(script) { value ->
                ref.set(unwrap(value))
                latch.countDown()
            }
        }
        assertTrue(latch.await(20, TimeUnit.SECONDS))
        return ref.get()
    }

    private fun unwrap(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try {
            val value = JSONArray("[$raw]").opt(0)
            value?.toString() ?: ""
        } catch (_: Exception) {
            raw.trim().removeSurrounding("\"")
        }
    }

    private fun json(text: String): JSONObject =
        try {
            JSONObject(text)
        } catch (_: Exception) {
            JSONObject()
        }

    private fun writeReport(lines: List<String>) {
        val text = lines.joinToString("\n")
        File(files(), "silicon-beryllium-deus-qualification.txt").writeText(text)
        android.util.Log.i("SBD_QUAL", text)
    }

    private fun files(): File =
        InstrumentationRegistry.getInstrumentation().targetContext.filesDir

    private fun deleteDisposable() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching { ProfileStore.getInstance().deleteProfile(PROFILE) }
            runCatching { ProfileStore.getInstance().deleteProfile(BOOT_PROFILE) }
            runCatching { ProfileStore.getInstance().deleteProfile(FRESH_PROFILE) }
            runCatching { ProfileStore.getInstance().deleteProfile(EMPTY_PROFILE) }
        }
    }

    private fun tapCentre(web: WebView) {
        val point = centre(web)
        shell("input tap ${point.first} ${point.second}")
    }

    private fun swipeCentre(web: WebView) {
        val loc = location(web)
        val x1 = loc[0] + webWidth(web) / 3
        val x2 = loc[0] + (webWidth(web) * 2) / 3
        val y = loc[1] + webHeight(web) / 2
        shell("input swipe $x1 $y $x2 $y 300")
    }

    private fun holdCentre(web: WebView) {
        val point = centre(web)
        shell("input swipe ${point.first} ${point.second} ${point.first} ${point.second} 800")
    }

    private fun centre(web: WebView): Pair<Int, Int> {
        val loc = location(web)
        return (loc[0] + webWidth(web) / 2) to (loc[1] + webHeight(web) / 2)
    }

    private fun location(web: WebView): IntArray {
        val loc = IntArray(2)
        val latch = CountDownLatch(1)
        web.post {
            web.getLocationOnScreen(loc)
            latch.countDown()
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return loc
    }

    private fun webWidth(web: WebView): Int {
        val ref = AtomicInteger(0)
        val latch = CountDownLatch(1)
        web.post {
            ref.set(web.width)
            latch.countDown()
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return ref.get()
    }

    private fun webHeight(web: WebView): Int {
        val ref = AtomicInteger(0)
        val latch = CountDownLatch(1)
        web.post {
            ref.set(web.height)
            latch.countDown()
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return ref.get()
    }

    private fun mouseMoved(before: JSONObject, after: JSONObject): Boolean {
        if (!after.has("x") || !after.has("y")) return false
        if (!before.has("x") || !before.has("y")) return after.optBoolean("over")
        return after.optDouble("x") != before.optDouble("x") ||
            after.optDouble("y") != before.optDouble("y")
    }

    private fun waitSize(expected: String): String {
        val deadline = System.currentTimeMillis() + 8_000
        var size = ""
        while (System.currentTimeMillis() < deadline) {
            size = shell("wm size").trim()
            if (size.contains(expected)) return size
            Thread.sleep(200)
        }
        return size
    }

    private fun waitInnerWidth(web: WebView, min: Int, max: Int) {
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline) {
            val width = json(eval(web, PROBE)).optInt("viewW")
            if (width in min..max) return
            Thread.sleep(200)
        }
    }

    private fun restoreIntoFreshProfile(
        scenario: ActivityScenario<WebViewProbeActivity>,
        captured: String?,
        seed: Double,
    ): String {
        if (captured == null) return "FAIL no-save"
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching { ProfileStore.getInstance().deleteProfile(FRESH_PROFILE) }
            ProfileStore.getInstance().getOrCreateProfile(FRESH_PROFILE)
        }
        val html = StorageBootstrap.document(
            DocumentPhase.WRITE,
            SiliconBerylliumDeusSave.STORAGE_KEY,
            captured,
        )
        val boot = attachBootstrap(scenario, FRESH_PROFILE, html)
        val confirmed = runBlocking {
            withContext(Dispatchers.Main) { adapter.confirmBootstrap(boot) }
        }
        destroyWeb(scenario, boot)
        if (!confirmed) return "FAIL bootstrap"
        val web = addWeb(scenario, AtomicInteger(0), FRESH_PROFILE)
        val ready = waitReady(web, 90_000)
        val verdict = runBlocking {
            withContext(Dispatchers.Main) { adapter.confirmNativeLoad(web, captured) }
        }
        val liveSeed = json(eval(web, RUNTIME)).optDouble("seed", Double.NaN)
        destroyWeb(scenario, web)
        return if (ready && verdict == RuntimeVerdict.ACCEPTED && liveSeed == seed) {
            "PASS"
        } else {
            "FAIL ready=$ready verdict=$verdict seedSame=${liveSeed == seed}"
        }
    }

    private fun missingSave(scenario: ActivityScenario<WebViewProbeActivity>): String {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching { ProfileStore.getInstance().deleteProfile(EMPTY_PROFILE) }
            ProfileStore.getInstance().getOrCreateProfile(EMPTY_PROFILE)
        }
        val html = StorageBootstrap.document(DocumentPhase.PEEK, SiliconBerylliumDeusSave.STORAGE_KEY, null)
        val web = attachBootstrap(scenario, EMPTY_PROFILE, html)
        val confirmed = runBlocking {
            withContext(Dispatchers.Main) { adapter.confirmBootstrap(web) }
        }
        val peeked = peek(web)
        destroyWeb(scenario, web)
        return if (confirmed && peeked is PeekOutcome.Empty) "PASS" else "FAIL confirmed=$confirmed peek=$peeked"
    }

    private fun bootstrapRoundTrip(scenario: ActivityScenario<WebViewProbeActivity>, captured: String?): String {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching { ProfileStore.getInstance().deleteProfile(BOOT_PROFILE) }
            ProfileStore.getInstance().getOrCreateProfile(BOOT_PROFILE)
        }
        val peekHtml = StorageBootstrap.document(DocumentPhase.PEEK, SiliconBerylliumDeusSave.STORAGE_KEY, null)
        val peekWeb = attachBootstrap(scenario, BOOT_PROFILE, peekHtml)
        val peekConfirmed = runBlocking {
            withContext(Dispatchers.Main) { adapter.confirmBootstrap(peekWeb) }
        }
        val emptyPeek = peek(peekWeb)
        destroyWeb(scenario, peekWeb)
        if (!peekConfirmed || emptyPeek !is PeekOutcome.Empty) {
            return "FAIL empty confirmed=$peekConfirmed peek=$emptyPeek"
        }
        if (captured == null) return "FAIL no-save"
        val writeHtml = StorageBootstrap.document(
            DocumentPhase.WRITE,
            SiliconBerylliumDeusSave.STORAGE_KEY,
            captured,
        )
        val writeWeb = attachBootstrap(scenario, BOOT_PROFILE, writeHtml)
        val writeConfirmed = runBlocking {
            withContext(Dispatchers.Main) { adapter.confirmBootstrap(writeWeb) }
        }
        val written = peek(writeWeb)
        destroyWeb(scenario, writeWeb)
        val matched = written is PeekOutcome.Value && primaryOf(written.payload) == primaryOf(captured)
        return if (writeConfirmed && matched) "PASS" else "FAIL write confirmed=$writeConfirmed matched=$matched"
    }

    private fun attachBootstrap(
        scenario: ActivityScenario<WebViewProbeActivity>,
        profile: String,
        html: String,
    ): WebView {
        val webRef = AtomicReference<WebView>()
        val latch = CountDownLatch(1)
        scenario.onActivity { activity ->
            val web = WebView(activity)
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            WebViewCompat.setProfile(web, profile)
            activity.findViewById<ViewGroup>(android.R.id.content).addView(
                web,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            web.loadDataWithBaseURL(URL, html, "text/html", "utf-8", null)
            webRef.set(web)
            latch.countDown()
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        return webRef.get()
    }

    private fun destroyWeb(scenario: ActivityScenario<WebViewProbeActivity>, web: WebView) {
        scenario.onActivity {
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
    }

    private fun shell(command: String): String {
        val parcel: ParcelFileDescriptor =
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(parcel).use { stream ->
            InputStreamReader(stream).readText()
        }
    }

    companion object {
        private const val PROFILE = "hub-qual-silicon-beryllium-deus"
        private const val BOOT_PROFILE = "hub-qual-silicon-beryllium-deus-boot"
        private const val FRESH_PROFILE = "hub-qual-silicon-beryllium-deus-fresh"
        private const val EMPTY_PROFILE = "hub-qual-silicon-beryllium-deus-empty"
        private const val URL = "https://demonin.com/games/siliconBerylliumDeus/"
        private const val MOUSE =
            "(function(){ if (!window.sibede || !window.sibede.mouse) return '{}';" +
                " var m = window.sibede.mouse; return JSON.stringify({x:m.x,y:m.y,down:!!m.down,over:!!m.over}); })()"
        private const val COUNT_MOUSE =
            "(function(){ window.__hubSbdDowns = 0;" +
                " if (!window.__hubSbdCount) { window.__hubSbdCount = true;" +
                "  window.addEventListener('mousedown', function(){ window.__hubSbdDowns = (window.__hubSbdDowns||0)+1; }, true); }" +
                " return 'ok'; })()"
        private const val MOUSE_COUNT =
            "(function(){ return JSON.stringify({down: window.__hubSbdDowns || 0}); })()"
        private const val PROBE =
            "(function(){ var c=document.getElementById('screen');" +
                " var box = c ? c.getBoundingClientRect() : {width:0,height:0};" +
                " var scale = window.visualViewport ? visualViewport.scale : 1;" +
                " return JSON.stringify({title: document.title || '', canvas: !!c, sibede: !!window.sibede," +
                " webgl: !!(c && c.width === 480 && c.height === 320), intro: !!(window.sibede && !window.sibede.introRevealed)," +
                " power: !!(window.sibede && window.sibede.powerWaiting)," +
                " cssW: Math.round(box.width), cssH: Math.round(box.height)," +
                " bufW: c ? c.width : 0, bufH: c ? c.height : 0," +
                " viewW: document.documentElement.clientWidth || window.innerWidth," +
                " viewH: document.documentElement.clientHeight || window.innerHeight, scale: scale}); })()"
        private const val RUNTIME =
            "(function(){ if (!window.sibede || !window.sibede.world) return '{}';" +
                " return JSON.stringify({seed: window.sibede.world.seed}); })()"
        private const val TOUCH_PROBE =
            "(function(){ return JSON.stringify({installed: !!window.__hubSbdInput," +
                " canvas: !!document.getElementById('screen'), pad: !!document.getElementById('hub-sbd-pad')}); })()"
        private const val OVERLAY =
            "(function(){ var nodes = document.querySelectorAll('[id*=hub], [class*=hub-overlay], [id*=overlay]');" +
                " var hub = 0; for (var i = 0; i < nodes.length; i++) {" +
                "  var id = nodes[i].id || ''; if (id && id !== 'hub-sbd-pad') hub += 1; }" +
                " return JSON.stringify({hub: hub, canvas: !!document.getElementById('screen')," +
                " pad: !!document.getElementById('hub-sbd-pad')}); })()"
    }
}
