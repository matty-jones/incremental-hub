package com.example.hub

import android.os.ParcelFileDescriptor
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import com.example.hub.games.EnvelopeDecode
import com.example.hub.games.EtherealFarmAdapter
import com.example.hub.games.EtherealFarmSave
import com.example.hub.games.PayloadDigest
import com.example.hub.games.PeekOutcome
import com.example.hub.games.QualificationResult
import com.example.hub.games.SaveEnvelope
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
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Disposable Ethereal Farm profile. Does not open a personal `hub-game-*` profile.
 * Records hashes and lengths, not save text.
 */
@RunWith(AndroidJUnit4::class)
class EtherealFarmQualificationTest {
    private val adapter = EtherealFarmAdapter()
    private val ticket = QualificationResult("ethereal-farm", "Ethereal Farm", emptyList())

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
            deleteDisposable()
            writeReport(lines)
        }
        val text = lines.joinToString("\n")
        assertFalse(text, text.contains("=FAIL") || text.contains("=BLOCKED"))
    }

    private fun runSession(lines: ArrayList<String>) {
        ActivityScenario.launch(WebViewProbeActivity::class.java).use { scenario ->
            val finishes = AtomicInteger(0)
            val web = addWeb(scenario, finishes)
            val ready = waitReady(web, 120_000)
            val probe = json(eval(web, PROBE))
            lines += "caseTitle=" + if (
                ready &&
                    EtherealFarmSave.titleLooksLikeGame(probe.optString("title")) &&
                    probe.optString("prefix") == EtherealFarmSave.PREFIX
            ) {
                "PASS"
            } else {
                "FAIL"
            }
            lines += "title=" + probe.optString("title")
            lines += "prefix=" + probe.optString("prefix")
            lines += "saveNow=" + probe.optString("saveNow")
            lines += "surface=" + probe.optString("surface") +
                " " + probe.optInt("surfaceW") + "x" + probe.optInt("surfaceH") +
                " view=" + probe.optInt("viewW") + "x" + probe.optInt("viewH") +
                " cells=" + probe.optInt("cells") +
                " button=" + probe.optInt("buttonW") + "x" + probe.optInt("buttonH")
            val clipped = probe.optInt("surfaceW") > probe.optInt("viewW") + 16 && probe.optInt("viewW") > 0
            lines += "canvasClip=" + if (clipped) "YES" else "no"
            if (!ready) {
                lines += "caseSave=BLOCKED no-ready-game"
                return
            }
            val captured = capture(web)
            Thread.sleep(1_000)
            val keys = eval(web, "JSON.stringify(Object.keys(localStorage))")
            lines += "caseSaveDecline=" + decline()
            lines += "keys=$keys"
            val capturedOk = captured != null && valid(captured)
            val primary = primaryOf(captured)
            lines += "caseSave=" + if (
                capturedOk &&
                    primary != null &&
                    primary.startsWith("EF") &&
                    keys.contains("\"${EtherealFarmSave.PRIMARY}\"")
            ) {
                "PASS"
            } else {
                "FAIL"
            }
            lines += "caseSaveHash=" + digest(captured)
            lines += "caseSaveSummary=" + summary(captured)
            val peeked = peek(web)
            lines += "caseRoundTrip=" + if (
                capturedOk && peeked is PeekOutcome.Value && peeked.payload == captured
            ) {
                "PASS"
            } else {
                "FAIL"
            }
            if (primary != null) {
                eval(web, "localStorage.setItem('${EtherealFarmSave.PRIMARY}', 'EFCASF'); 'ok'")
                val truncated = peek(web)
                val truncatedRejected = truncated is PeekOutcome.Value && !valid(truncated.payload)
                eval(web, "localStorage.setItem('${EtherealFarmSave.PRIMARY}', ${JSONObject.quote(primary)}); 'ok'")
                val newer = "EFCASG" + "B" + "A".repeat(15)
                eval(web, "localStorage.setItem('${EtherealFarmSave.PRIMARY}', ${JSONObject.quote(newer)}); 'ok'")
                val future = peek(web)
                val futureKept = future is PeekOutcome.Value &&
                    valid(future.payload) &&
                    adapter.summarize(future.payload).standing == com.example.hub.games.SaveStanding.UNORDERABLE
                eval(web, "localStorage.setItem('${EtherealFarmSave.PRIMARY}', ${JSONObject.quote(primary)}); 'ok'")
                val restored = peek(web)
                lines += "caseTruncated=" + if (truncatedRejected) "PASS" else "FAIL"
                lines += "caseNewer=" + if (futureKept) "PASS" else "FAIL"
                lines += "caseRestored=" + if (restored is PeekOutcome.Value && restored.payload == captured) {
                    "PASS"
                } else {
                    "FAIL"
                }
                val dailySave = "EFCASFo" + "A".repeat(15)
                eval(
                    web,
                    "localStorage.setItem('${EtherealFarmSave.DAILY1}', ${JSONObject.quote(dailySave)}); 'ok'",
                )
                val withDaily = peek(web)
                val dailySummary = if (withDaily is PeekOutcome.Value) summary(withDaily.payload) else ""
                val dailyChosen = withDaily is PeekOutcome.Value &&
                    adapter.chooseStored(listOf(withDaily.payload)) == withDaily.payload &&
                    dailySummary.contains("source=primary") &&
                    !dailySummary.contains("source=daily")
                eval(web, "localStorage.removeItem('${EtherealFarmSave.DAILY1}'); 'ok'")
                lines += "caseDaily=" + if (dailyChosen) "PASS" else "FAIL"
            } else {
                lines += "caseTruncated=BLOCKED no-primary"
                lines += "caseNewer=BLOCKED no-primary"
                lines += "caseRestored=BLOCKED no-primary"
                lines += "caseDaily=BLOCKED no-primary"
            }
            val beforeGap = primaryOf(peek(web))
            eval(web, SHIFT_CLOCK)
            val sawComputing = waitUntil(15_000, 50) {
                eval(web, "document.body && document.body.innerText.indexOf('Computing') >= 0 ? 'yes' : 'no'") == "yes"
            }
            val during = if (sawComputing) capture(web) else null
            val duringDecline = decline()
            val afterComputing = primaryOf(peek(web))
            lines += "caseComputing=" + when {
                !sawComputing -> "UNAVAILABLE"
                during == null && duringDecline.contains("Computing") && beforeGap == afterComputing -> "PASS"
                else -> "FAIL"
            }
            lines += "caseComputingDecline=$duringDecline"
            val sawDelta = waitUntil(90_000, 400) {
                eval(
                    web,
                    "document.body && document.body.innerText.indexOf('Large time delta') >= 0 ? 'yes' : 'no'",
                ) == "yes"
            }
            eval(web, RESTORE_CLOCK)
            lines += "caseGap=" + if (sawComputing || sawDelta) "PASS" else "FAIL"
            lines += "caseGapComputing=$sawComputing delta=$sawDelta"
            val afterGap = primaryOf(peek(web))
            lines += "caseGapPrimarySame=" + (beforeGap != null && beforeGap == afterGap)
            val beforeFold = primaryOf(peek(web)).orEmpty()
            val beforeSize = shell("wm size").replace("\n", " ")
            shell("cmd device_state state 0")
            Thread.sleep(1_200)
            val foldedSize = shell("wm size").replace("\n", " ")
            shell("cmd device_state state 2")
            Thread.sleep(1_200)
            val afterFold = primaryOf(peek(web)).orEmpty()
            val folded = foldedSize.isNotBlank() && foldedSize != beforeSize
            lines += "caseFold=" + when {
                !folded -> "UNAVAILABLE"
                beforeFold.isNotEmpty() && beforeFold == afterFold -> "PASS"
                else -> "FAIL"
            }
            lines += "caseFoldSize=$beforeSize -> $foldedSize hashSame=${beforeFold == afterFold}"
            lines += "caseBeta=SKIPPED reason-9-not-returned-by-decState-05a2d00"
            scenario.onActivity {
                (web.parent as? android.view.ViewGroup)?.removeView(web)
                web.loadUrl("about:blank")
                web.destroy()
            }
        }
    }

    private fun capture(web: WebView): String? = runBlocking {
        withContext(Dispatchers.Main) { adapter.capture(web, ticket) }
    }

    private fun peek(web: WebView): PeekOutcome = runBlocking {
        withContext(Dispatchers.Main) { adapter.peekStorage(web) }
    }

    private fun valid(payload: String): Boolean = runBlocking { adapter.validate(payload) }

    private fun decline(): String = adapter.captureDecline().orEmpty()

    private fun summary(payload: String?): String =
        if (payload == null) "none" else adapter.summarize(payload).detail

    private fun primaryOf(payload: String?): String? {
        if (payload == null) return null
        val decoded = SaveEnvelope.decode(payload, adapter.envelopePolicy())
        return (decoded as? EnvelopeDecode.Ok)?.bundle?.slot(EtherealFarmSave.PRIMARY)?.value
    }

    private fun primaryOf(outcome: PeekOutcome): String? =
        if (outcome is PeekOutcome.Value) primaryOf(outcome.payload) else null

    private fun digest(payload: String?): String {
        if (payload == null) return "absent"
        return "envelope=" + PayloadDigest.sha256(payload) +
            " primary=" + PayloadDigest.sha256OrAbsent(primaryOf(payload)) +
            " len=" + payload.length
    }

    private fun waitReady(web: WebView, timeoutMs: Long): Boolean = runBlocking {
        withContext(Dispatchers.Main) { adapter.awaitReady(web, timeoutMs) }
    }

    private fun waitUntil(timeoutMs: Long, stepMs: Long = 400, accept: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (accept()) return true
            Thread.sleep(stepMs)
        }
        return false
    }

    private fun addWeb(scenario: ActivityScenario<WebViewProbeActivity>, finishes: AtomicInteger): WebView {
        val ref = AtomicReference<WebView>()
        val latch = CountDownLatch(1)
        scenario.onActivity { activity ->
            val web = WebView(activity)
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.useWideViewPort = true
            web.settings.loadWithOverviewMode = true
            web.settings.textZoom = 100
            WebViewCompat.setProfile(web, PROFILE)
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    finishes.incrementAndGet()
                }
            }
            activity.findViewById<android.view.ViewGroup>(android.R.id.content).addView(
                web,
                android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            web.loadUrl(URL)
            ref.set(web)
            latch.countDown()
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        return ref.get()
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
        File(files(), "ethereal-farm-qualification.txt").writeText(text)
        android.util.Log.i("EF_QUAL", text)
    }

    private fun files(): File =
        InstrumentationRegistry.getInstrumentation().targetContext.filesDir

    private fun deleteDisposable() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching { ProfileStore.getInstance().deleteProfile(PROFILE) }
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
        private const val PROFILE = "hub-qual-ethereal-farm"
        private const val URL = "https://lodev.org/etherealfarm/"
        private val PROBE =
            "(function(){" +
                " var nodes = document.querySelectorAll('canvas, [role=\"cell\"], .pixelated');" +
                " var best = null;" +
                " for (var i = 0; i < nodes.length; i++) {" +
                " var rect = nodes[i].getBoundingClientRect();" +
                " if (!best || rect.width * rect.height > best.width * best.height) best = rect;" +
                " }" +
                " var button = document.getElementById('settings_button');" +
                " var buttonBox = button ? button.getBoundingClientRect() : {width:0,height:0};" +
                " var kind = 'none';" +
                " if (document.querySelector('canvas')) kind = 'canvas';" +
                " else if (document.querySelector('[role=\"cell\"]')) kind = 'cell';" +
                " else if (document.querySelector('.pixelated')) kind = 'pixelated';" +
                " return JSON.stringify({title: document.title || '', prefix: window.localstorageNameHTML || ''," +
                " saveNow: typeof saveNow, surface: kind," +
                " surfaceW: best ? Math.round(best.width) : 0, surfaceH: best ? Math.round(best.height) : 0," +
                " cells: document.querySelectorAll('[role=\"cell\"]').length," +
                " buttonW: Math.round(buttonBox.width), buttonH: Math.round(buttonBox.height)," +
                " viewW: window.innerWidth || 0, viewH: window.innerHeight || 0});" +
                "})()"
        private val SHIFT_CLOCK =
            "(function(){ if (!window.__efRealNow) window.__efRealNow = Date.now.bind(Date);" +
                " var base = window.__efRealNow();" +
                " Date.now = function(){ return base + 7200 * 1000; }; return 'shifted'; })()"
        private val RESTORE_CLOCK =
            "(function(){ if (window.__efRealNow) Date.now = window.__efRealNow; return 'restored'; })()"
    }
}
