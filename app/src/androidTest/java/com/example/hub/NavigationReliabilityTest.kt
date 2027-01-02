package com.example.hub

import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.hub.games.EtherealFarmAdapter
import com.example.hub.session.DocumentGate
import com.example.hub.session.DocumentPhase
import com.example.hub.session.NavClaim
import com.example.hub.session.NavEvent
import com.example.hub.session.NavigationObservation
import com.example.hub.session.NavigationWatch
import com.example.hub.session.StorageBootstrap
import com.example.hub.session.attributeNavigation
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Local documents only. The live game site is not loaded.
 */
@RunWith(AndroidJUnit4::class)
class NavigationReliabilityTest {
    @Test
    fun bootstrapAndGameDocumentsStayDistinctWithoutAFinishCallback() {
        val launch = "https://lodev.org/etherealfarm/"
        val gate = DocumentGate().apply {
            launchUrl = launch
            storageKey = "ef_state"
            phase = DocumentPhase.PEEK
        }
        val bootstrapServes = AtomicInteger(0)
        val gameServes = AtomicInteger(0)
        val finishes = AtomicInteger(0)
        val claims = ArrayList<NavClaim>()
        ActivityScenario.launch(WebViewProbeActivity::class.java).use { scenario ->
            val webRef = AtomicReference<WebView>()
            scenario.onActivity { activity ->
                val web = WebView(activity)
                web.settings.javaScriptEnabled = true
                web.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        val spec = gate.current()
                        val url = request.url.toString()
                        if (StorageBootstrap.shouldServe(spec, url, request.isForMainFrame)) {
                            bootstrapServes.incrementAndGet()
                            val html = StorageBootstrap.document(spec.phase, spec.storageKey, spec.payload)
                            return htmlResponse(html)
                        }
                        if (request.isForMainFrame && StorageBootstrap.matchesLaunch(url, launch)) {
                            gameServes.incrementAndGet()
                            return htmlResponse(GAME_PAGE)
                        }
                        return null
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        val current = url
                        if (current != null) {
                            val attributed = attributeNavigation(claims.toList(), current, NavEvent.FINISHED)
                            if (attributed.claim != null) {
                                val index = claims.indexOfFirst { it.navigationId == attributed.claim.navigationId }
                                if (index >= 0) claims[index] = attributed.claim
                            }
                        }
                        finishes.incrementAndGet()
                    }
                }
                activity.findViewById<ViewGroup>(android.R.id.content).addView(
                    web,
                    ViewGroup.LayoutParams(400, 800),
                )
                webRef.set(web)
                claims.add(claim(gate.current().navigationId, gate.current().targetUrl, "peek"))
                web.loadUrl(gate.current().targetUrl)
            }
            waitUntil { bootstrapServes.get() == 1 && finishes.get() >= 1 }
            val bootstrapProbe = eval(webRef.get(), NavigationWatch.PROBE)
            assertEquals(
                NavigationObservation.BOOTSTRAP_VISIBLE,
                NavigationWatch.classify(unwrap(bootstrapProbe), launch, timedOut = false),
            )
            assertEquals(0, gameServes.get())
            scenario.onActivity {
                gate.phase = DocumentPhase.GAME
                claims.add(claim(gate.current().navigationId, launch, "game"))
                webRef.get().loadUrl(gate.current().targetUrl)
            }
            waitUntil { gameServes.get() == 1 && finishes.get() >= 2 }
            val gameProbe = eval(webRef.get(), NavigationWatch.PROBE)
            assertEquals(
                NavigationObservation.GAME_LOADED_NOT_READY,
                NavigationWatch.classify(unwrap(gameProbe), launch, timedOut = false),
            )
            val duplicate = attributeNavigation(claims.toList(), launch, NavEvent.FINISHED)
            assertNull(duplicate.claim)
            assertEquals("duplicate-finished", duplicate.staleReason)
            scenario.onActivity {
                webRef.get().layout(0, 0, 800, 400)
                webRef.get().loadUrl(launch)
            }
            waitUntil { gameServes.get() == 2 }
            val warm = eval(webRef.get(), NavigationWatch.PROBE)
            assertEquals(
                NavigationObservation.GAME_LOADED_NOT_READY,
                NavigationWatch.classify(unwrap(warm), launch, timedOut = false),
            )
            scenario.onActivity {
                webRef.get().loadDataWithBaseURL(launch, COMPUTING_PAGE, "text/html", "utf-8", null)
            }
            val computing = eval(webRef.get(), NavigationWatch.PROBE)
            assertEquals(
                NavigationObservation.NATIVE_OFFLINE_COMPUTING,
                NavigationWatch.classify(unwrap(computing), launch, timedOut = false),
            )
            scenario.onActivity { webRef.get().destroy() }
            scenario.onActivity { activity ->
                val web = WebView(activity)
                web.settings.javaScriptEnabled = true
                activity.findViewById<ViewGroup>(android.R.id.content).addView(
                    web,
                    ViewGroup.LayoutParams(400, 800),
                )
                webRef.set(web)
                web.loadDataWithBaseURL(launch, GAME_PAGE, "text/html", "utf-8", null)
            }
            val reopened = eval(webRef.get(), NavigationWatch.PROBE)
            assertEquals(
                NavigationObservation.GAME_LOADED_NOT_READY,
                NavigationWatch.classify(unwrap(reopened), launch, timedOut = false),
            )
            scenario.onActivity { webRef.get().destroy() }
        }
    }

    @Test
    fun blockingScriptKeepsTheFirstDocumentLoading() {
        val launch = "https://lodev.org/etherealfarm/"
        val release = CountDownLatch(1)
        val seen = CountDownLatch(1)
        val mainFrames = AtomicInteger(0)
        ActivityScenario.launch(WebViewProbeActivity::class.java).use { scenario ->
            val webRef = AtomicReference<WebView>()
            scenario.onActivity { activity ->
                val web = WebView(activity)
                web.settings.javaScriptEnabled = true
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    WebViewCompat.addDocumentStartJavaScript(
                        web,
                        NavigationWatch.observerScript(7, "7t1"),
                        setOf("https://lodev.org"),
                    )
                }
                web.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        val url = request.url.toString()
                        if (request.isForMainFrame) {
                            mainFrames.incrementAndGet()
                            return htmlResponse(SLOW_PAGE)
                        }
                        if (url.endsWith("hold.js")) {
                            seen.countDown()
                            release.await(8, TimeUnit.SECONDS)
                            return WebResourceResponse(
                                "text/javascript",
                                "utf-8",
                                ByteArrayInputStream("/*loaded*/".toByteArray(StandardCharsets.UTF_8)),
                            )
                        }
                        return null
                    }
                }
                activity.findViewById<ViewGroup>(android.R.id.content).addView(
                    web,
                    ViewGroup.LayoutParams(400, 800),
                )
                webRef.set(web)
                web.loadUrl(launch)
            }
            assertTrue(seen.await(10, TimeUnit.SECONDS))
            val raw = unwrap(eval(webRef.get(), NavigationWatch.PROBE))
            val json = JSONObject(raw)
            assertEquals("loading", json.getString("ready"))
            assertTrue(json.getBoolean("prefix"))
            assertTrue(json.getBoolean("button"))
            assertTrue(json.getInt("render") > 0)
            assertEquals(
                NavigationObservation.DOCUMENT_LOADING,
                NavigationWatch.classify(raw, launch, timedOut = false, committed = true),
            )
            assertFalse(NavigationWatch.canReload(NavigationObservation.DOCUMENT_LOADING))
            assertEquals("true", eval(webRef.get(), EtherealFarmAdapter.JS_READY).trim('"'))
            assertEquals(1, mainFrames.get())
            release.countDown()
            waitUntil { unwrap(eval(webRef.get(), "document.readyState")) == "complete" }
            val completed = unwrap(eval(webRef.get(), NavigationWatch.PROBE))
            assertEquals(
                NavigationObservation.GAME_LOADED_NOT_READY,
                NavigationWatch.classify(completed, launch, timedOut = false, committed = true),
            )
            assertEquals(1, mainFrames.get())
            val finished = attributeNavigation(
                listOf(
                    claim(7, launch, "game").copy(started = true, committed = true, documentToken = "7t1"),
                    claim(8, launch, "game").copy(documentToken = "8t2"),
                ),
                launch,
                NavEvent.FINISHED,
            )
            assertEquals(7L, finished.claim!!.navigationId)
            scenario.onActivity { webRef.get().destroy() }
        }
    }

    @Test
    fun failedOptionalResourceIsVisibleButTheDocumentCanBecomeReady() {
        val launch = "https://lodev.org/etherealfarm/"
        ActivityScenario.launch(WebViewProbeActivity::class.java).use { scenario ->
            val webRef = AtomicReference<WebView>()
            val finished = CountDownLatch(1)
            scenario.onActivity { activity ->
                val web = WebView(activity)
                web.settings.javaScriptEnabled = true
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    WebViewCompat.addDocumentStartJavaScript(
                        web,
                        NavigationWatch.observerScript(9, "9t1"),
                        setOf("https://lodev.org"),
                    )
                }
                web.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        val url = request.url.toString()
                        if (request.isForMainFrame) return htmlResponse(BROKEN_PAGE)
                        if (url.endsWith("missing.js")) {
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                404,
                                "missing",
                                emptyMap(),
                                ByteArrayInputStream(ByteArray(0)),
                            )
                        }
                        return null
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        finished.countDown()
                    }
                }
                activity.findViewById<ViewGroup>(android.R.id.content).addView(
                    web,
                    ViewGroup.LayoutParams(400, 800),
                )
                webRef.set(web)
                web.loadUrl(launch)
            }
            assertTrue(finished.await(10, TimeUnit.SECONDS))
            val raw = unwrap(eval(webRef.get(), NavigationWatch.PROBE))
            val details = JSONObject(raw)
            assertTrue((details.optJSONArray("resourceErrors")?.length() ?: 0) > 0)
            assertFalse(NavigationWatch.scriptFailed(raw))
            waitUntil {
                unwrap(eval(webRef.get(), "(function(){return String(!!document.getElementById('settings_button'));})()")) == "true"
            }
            assertFalse(NavigationWatch.scriptFailed(unwrap(eval(webRef.get(), NavigationWatch.PROBE))))
            scenario.onActivity { webRef.get().destroy() }
        }
    }

    private fun claim(id: Long, url: String, document: String) = NavClaim(
        navigationId = id,
        loadToken = id.toInt(),
        navigationEpoch = 0,
        webViewGeneration = 0,
        url = url,
        document = document,
    )

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        assertTrue(condition())
    }

    private fun eval(webView: WebView, script: String): String {
        val value = AtomicReference("")
        val latch = CountDownLatch(1)
        webView.post {
            webView.evaluateJavascript(script) { result ->
                value.set(result ?: "")
                latch.countDown()
            }
        }
        assertTrue(latch.await(15, TimeUnit.SECONDS))
        return value.get()
    }

    private fun unwrap(raw: String): String {
        val text = raw.trim()
        if (text.length >= 2 && text.first() == '"' && text.last() == '"') {
            return text.substring(1, text.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
        }
        return text
    }

    private fun htmlResponse(html: String): WebResourceResponse =
        WebResourceResponse(
            "text/html",
            "utf-8",
            ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)),
        )

    companion object {
        private const val GAME_PAGE =
            "<!DOCTYPE html><html><head><title>Ethereal Farm v0.18.5</title></head>" +
                "<body><div id=\"field\">field</div></body></html>"
        private const val COMPUTING_PAGE =
            "<!DOCTYPE html><html><head><title>Ethereal Farm v0.18.5</title></head>" +
                "<body><div style=\"width:200px;height:40px\">Computing</div></body></html>"
        private const val SLOW_PAGE =
            "<!DOCTYPE html><html><head><title>Ethereal Farm v0.18.5</title></head><body>" +
                "<script>var localstorageNameHTML='ef_state';</script>" +
                "<div id=\"settings_button\" style=\"width:30px;height:30px\"></div>" +
                "<div role=\"cell\" class=\"pixelated\" style=\"width:16px;height:16px\"></div>" +
                "<script src=\"hold.js\"></script></body></html>"
        private const val BROKEN_PAGE =
            "<!DOCTYPE html><html><head><title>Ethereal Farm v0.18.5</title></head>" +
                "<body><script src=\"missing.js\"></script>" +
                "<script>setTimeout(function(){var b=document.createElement('div');b.id='settings_button';" +
                "b.style.width='30px';b.style.height='30px';document.body.appendChild(b);},2500);</script></body></html>"
    }
}
