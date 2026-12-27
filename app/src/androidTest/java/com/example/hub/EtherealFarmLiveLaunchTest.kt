package com.example.hub

import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.hub.games.EnvelopeDecode
import com.example.hub.games.EtherealFarmAdapter
import com.example.hub.games.EtherealFarmSave
import com.example.hub.games.PeekOutcome
import com.example.hub.games.QualificationResult
import com.example.hub.games.RuntimeVerdict
import com.example.hub.games.SaveEnvelope
import com.example.hub.games.StorageSlot
import com.example.hub.session.NavigationWatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Live remote Ethereal Farm launches on a disposable profile.
 * Does not open `hub-game-*` or `hub_database`.
 */
@RunWith(AndroidJUnit4::class)
class EtherealFarmLiveLaunchTest {
    private val adapter = EtherealFarmAdapter()
    private val ticket = QualificationResult("ethereal-farm", "Ethereal Farm", emptyList())

    @Test
    fun coldWarmLaunchCaptureAndFailedLoadKeepTheCheckpoint() {
        val lines = ArrayList<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching { ProfileStore.getInstance().deleteProfile(PROFILE) }
            ProfileStore.getInstance().getOrCreateProfile(PROFILE)
        }
        try {
            ActivityScenario.launch(WebViewProbeActivity::class.java).use { scenario ->
                val plain = launch(scenario, Mode.PLAIN, clearStorage = true)
                lines += "plainCold=${plain.summary()}"
                assertTrue(plain.detail, plain.ready)
                assertTrue(plain.title, EtherealFarmSave.titleLooksLikeGame(plain.title) || plain.prefix == EtherealFarmSave.PREFIX)

                val observed = launch(scenario, Mode.OBSERVED, clearStorage = true)
                lines += "observedCold=${observed.summary()}"
                assertTrue(observed.detail, observed.ready)
                assertEquals(EtherealFarmSave.PREFIX, observed.prefix)
                assertTrue(observed.title, observed.title.isNotBlank())
                assertTrue(observed.detail, observed.bootSeen)

                repeat(2) { index ->
                    val cold = launch(scenario, Mode.OBSERVED, clearStorage = true)
                    lines += "repeatCold$index=${cold.summary()}"
                    assertTrue(cold.detail, cold.ready)
                }

                val warm = launch(scenario, Mode.OBSERVED, clearStorage = false)
                lines += "warm=${warm.summary()}"
                assertTrue(warm.detail, warm.ready)

                val web = currentWeb(scenario)
                val captured = capture(web)
                lines += "capture=${adapter.captureReport()} decline=${adapter.captureDecline()} present=${captured != null}"
                assertTrue("capture failed ${adapter.captureDecline()} ${adapter.captureReport()}", captured != null)
                assertTrue(valid(captured!!))
                val peeked = peek(web)
                assertTrue(peeked is PeekOutcome.Value && peeked.payload == captured)

                val primary = primaryOf(captured)!!
                val progressedPrimary = withTicks(primary, 4)
                val intended = SaveEnvelope.encode(listOf(StorageSlot(EtherealFarmSave.PRIMARY, progressedPrimary)))
                eval(web, "localStorage.removeItem('${EtherealFarmSave.PRIMARY}'); 'cleared'")
                reload(scenario, web)
                val failedReady = waitReady(web, 90_000)
                val failed = runBlocking {
                    withContext(Dispatchers.Main) { adapter.confirmNativeLoad(web, intended) }
                }
                val afterFail = eval(web, "localStorage.getItem('${EtherealFarmSave.PRIMARY}')")
                lines += "failedLoad ready=$failedReady verdict=$failed liveTicks=${EtherealFarmSave.header(afterFail)?.ticksCode} title=${eval(web, "document.title")}"
                assertEquals(RuntimeVerdict.REJECTED, failed)
                assertEquals(progressedPrimary, primaryOf(intended))

                eval(web, "localStorage.setItem('${EtherealFarmSave.PRIMARY}', ${JSONObject.quote(primary)}); 'ok'")
                reload(scenario, web)
                assertTrue(waitReady(web, 90_000))
                val restored = peek(web)
                val restoredPrimary = primaryOf(if (restored is PeekOutcome.Value) restored.payload else null)
                lines += "restoredValid=${restoredPrimary != null && EtherealFarmSave.acceptable(restoredPrimary)}"
                assertTrue(restoredPrimary != null && EtherealFarmSave.acceptable(restoredPrimary))
                val ordinary = runBlocking {
                    withContext(Dispatchers.Main) { adapter.confirmNativeLoad(web, captured) }
                }
                lines += "ordinaryAfterRestore=$ordinary"
                assertEquals(RuntimeVerdict.ACCEPTED, ordinary)
            }
        } finally {
            writeReport(lines)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                runCatching { ProfileStore.getInstance().deleteProfile(PROFILE) }
            }
        }
    }

    private fun launch(
        scenario: ActivityScenario<WebViewProbeActivity>,
        mode: Mode,
        clearStorage: Boolean,
    ): Sample {
        val finishes = AtomicInteger(0)
        val startedAt = System.currentTimeMillis()
        val web = attach(scenario, mode, finishes)
        if (clearStorage) {
            waitUntil(30_000) { finishes.get() > 0 }
            eval(web, "try { localStorage.clear(); } catch (e) {} 'cleared'")
            finishes.set(0)
            scenario.onActivity { web.loadUrl(URL) }
        }
        var firstJsMs = -1L
        val deadline = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < deadline) {
            val ping = eval(web, "document.readyState + '|' + (document.title || '')")
            if (firstJsMs < 0 && ping.isNotBlank()) firstJsMs = System.currentTimeMillis() - startedAt
            if (waitReady(web, 800)) break
            Thread.sleep(200)
        }
        val ready = waitReady(web, 1_000)
        val probe = json(eval(web, PROBE))
        return Sample(
            ready = ready,
            title = probe.optString("title"),
            prefix = probe.optString("prefix"),
            firstJsMs = firstJsMs,
            readyMs = System.currentTimeMillis() - startedAt,
            finishes = finishes.get(),
            cells = probe.optInt("cells"),
            button = probe.optBoolean("button"),
            readyState = probe.optString("readyState"),
            bootSeen = probe.optBoolean("bootSeen"),
        )
    }

    private fun attach(
        scenario: ActivityScenario<WebViewProbeActivity>,
        mode: Mode,
        finishes: AtomicInteger,
    ): WebView {
        val ref = AtomicReference<WebView>()
        val latch = CountDownLatch(1)
        scenario.onActivity { activity ->
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            val previous = content.getChildAt(0) as? WebView
            content.removeAllViews()
            previous?.destroy()
            val web = WebView(activity)
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            web.settings.useWideViewPort = true
            web.settings.loadWithOverviewMode = true
            WebViewCompat.setProfile(web, PROFILE)
            if (mode == Mode.OBSERVED &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            ) {
                WebViewCompat.addDocumentStartJavaScript(
                    web,
                    EtherealFarmAdapter.JS_BOOT_OBSERVER,
                    setOf("https://lodev.org"),
                )
            }
            web.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    if (mode == Mode.OBSERVED) {
                        view.evaluateJavascript(NavigationWatch.observerScript(1L, "1t1"), null)
                        view.evaluateJavascript(EtherealFarmAdapter.JS_BOOT_OBSERVER, null)
                    }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    finishes.incrementAndGet()
                }
            }
            content.addView(
                web,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            web.loadUrl(URL)
            ref.set(web)
            latch.countDown()
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        return ref.get()
    }

    private fun reload(scenario: ActivityScenario<WebViewProbeActivity>, web: WebView) {
        val latch = CountDownLatch(1)
        scenario.onActivity {
            web.loadUrl(URL)
            latch.countDown()
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
    }

    private fun currentWeb(scenario: ActivityScenario<WebViewProbeActivity>): WebView {
        val ref = AtomicReference<WebView>()
        scenario.onActivity { activity ->
            ref.set(activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as WebView)
        }
        return ref.get()
    }

    private fun capture(web: WebView): String? = runBlocking {
        withContext(Dispatchers.Main) { adapter.capture(web, ticket) }
    }

    private fun peek(web: WebView): PeekOutcome = runBlocking {
        withContext(Dispatchers.Main) { adapter.peekStorage(web) }
    }

    private fun valid(payload: String): Boolean = runBlocking { adapter.validate(payload) }

    private fun waitReady(web: WebView, timeoutMs: Long): Boolean = runBlocking {
        withContext(Dispatchers.Main) { adapter.awaitReady(web, timeoutMs) }
    }

    private fun primaryOf(payload: String?): String? {
        if (payload == null) return null
        val decoded = SaveEnvelope.decode(payload, adapter.envelopePolicy())
        return (decoded as? EnvelopeDecode.Ok)?.bundle?.slot(EtherealFarmSave.PRIMARY)?.value
    }

    private fun withTicks(primary: String, ticksCode: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        EtherealFarmSave.header(primary) ?: return primary
        val index = if (EtherealFarmSave.header(primary)!!.version < 2 * 262144) 5 else 6
        return primary.substring(0, index) + alphabet[ticksCode.coerceIn(0, 63)] + primary.substring(index + 1)
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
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
        File(
            InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
            "ethereal-farm-live-launch.txt",
        ).writeText(text)
        android.util.Log.i("EF_LIVE", text)
    }

    private data class Sample(
        val ready: Boolean,
        val title: String,
        val prefix: String,
        val firstJsMs: Long,
        val readyMs: Long,
        val finishes: Int,
        val cells: Int,
        val button: Boolean,
        val readyState: String,
        val bootSeen: Boolean,
    ) {
        val detail: String
            get() = summary()

        fun summary(): String =
            "ready=$ready title=$title prefix=$prefix firstJsMs=$firstJsMs readyMs=$readyMs " +
                "finishes=$finishes cells=$cells button=$button readyState=$readyState bootSeen=$bootSeen"
    }

    private enum class Mode { PLAIN, OBSERVED }

    companion object {
        private const val PROFILE = "hub-qual-ethereal-farm"
        private const val URL = "https://lodev.org/etherealfarm/"
        private val PROBE =
            "(function(){" +
                " var button = document.getElementById('settings_button');" +
                " var boot = window.__hubEfBoot || null;" +
                " return JSON.stringify({title: document.title || '', prefix: window.localstorageNameHTML || ''," +
                " button: !!(button && button.getBoundingClientRect().width > 1)," +
                " cells: document.querySelectorAll('[role=\"cell\"]').length," +
                " readyState: document.readyState || ''," +
                " bootSeen: !!(boot && boot.seen)});" +
                "})()"
    }
}
