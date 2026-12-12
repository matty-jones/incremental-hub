package com.example.hub

import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.hub.games.EtherealFarmAdapter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs the production capture script against a local page. The live site is
 * not loaded except by the separate bundle checksum test.
 */
@RunWith(AndroidJUnit4::class)
class EtherealFarmCaptureContractTest {
    @Test
    fun manualSaveAutomaticRefusalAndPersistedFallback() {
        ActivityScenario.launch(WebViewProbeActivity::class.java).use { scenario ->
            val webRef = AtomicReference<WebView>()
            scenario.onActivity { activity ->
                val web = WebView(activity)
                web.settings.javaScriptEnabled = true
                web.settings.domStorageEnabled = true
                activity.findViewById<ViewGroup>(android.R.id.content).addView(
                    web,
                    ViewGroup.LayoutParams(400, 800),
                )
                webRef.set(web)
                web.loadDataWithBaseURL(ORIGIN, PAGE, "text/html", "utf-8", null)
            }
            val web = webRef.get()
            val manual = json(eval(web, EtherealFarmAdapter.jsCapture(manual = true)))
            assertEquals(true, manual.getBoolean("ok"))
            assertEquals(false, manual.getBoolean("persistedOnly"))
            assertEquals("sync", manual.getString("callback"))
            assertTrue(manual.getJSONObject("keys").getString("ef_state").startsWith("EF"))

            eval(web, "window.\$N = false; window.E.sa = 0; window.E.Ve = 0; window.E.bi = 0; window.E.ci = 0; window.E.wj = 0; window.E.zj = 0; true")
            val refused = json(eval(web, EtherealFarmAdapter.jsCapture(manual = false)))
            assertEquals("protected", refused.getString("reason"))
            assertEquals(false, refused.getBoolean("ok"))

            eval(web, AMBIGUOUS_GUARD)
            val ambiguous = json(eval(web, EtherealFarmAdapter.jsCapture(manual = false)))
            assertEquals("predicate-ambiguous", ambiguous.getString("reason"))

            eval(web, DELAYED_SAVE)
            val pending = json(eval(web, EtherealFarmAdapter.jsCapture(manual = true)))
            assertEquals(true, pending.optBoolean("pending"))
            val completed = json(waitStatus(web))
            assertEquals(false, completed.getBoolean("persistedOnly"))
            assertEquals("async", completed.getString("callback"))

            eval(web, "delete window.SN; localStorage.setItem('ef_state', '$PRIMARY'); true")
            val persisted = json(eval(web, EtherealFarmAdapter.jsCapture(manual = true)))
            assertEquals(true, persisted.getBoolean("persistedOnly"))
            assertEquals(PRIMARY, persisted.getJSONObject("keys").getString("ef_state"))

            val stored = json(eval(web, EtherealFarmAdapter.JS_PERSISTED_READ))
            assertEquals(true, stored.getBoolean("persistedOnly"))
            assertTrue(stored.getJSONObject("keys").getString("ef_state").startsWith("EF"))
            scenario.onActivity { web.destroy() }
        }
    }

    @Test
    fun pinnedBundleStillContainsTheSaveAndGuardMarkers() {
        val bytes = try {
            URL("https://lodev.org/etherealfarm/minified.js?v=20261108").readBytes()
        } catch (error: Exception) {
            Assume.assumeNoException("bundle download unavailable", error)
            return
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(EtherealFarmAdapter.BUNDLE_SHA256, digest)
        val text = bytes.toString(Charsets.UTF_8)
        assertEquals(1, count(text, EtherealFarmAdapter.BUNDLE_SAVE))
        assertEquals(1, count(text, EtherealFarmAdapter.BUNDLE_GUARD))
    }

    private fun waitStatus(web: WebView): String {
        val deadline = System.currentTimeMillis() + 5_000L
        var latest = ""
        while (System.currentTimeMillis() < deadline) {
            latest = eval(web, EtherealFarmAdapter.JS_CAPTURE_STATUS)
            val parsed = json(latest)
            if (!parsed.optBoolean("pending")) return latest
            Thread.sleep(50)
        }
        return latest
    }

    private fun json(raw: String): JSONObject = JSONObject(unwrap(raw))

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
            return text.substring(1, text.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\n", "\n")
        }
        return text
    }

    private fun count(text: String, needle: String): Int {
        var found = 0
        var from = 0
        while (true) {
            val index = text.indexOf(needle, from)
            if (index < 0) return found
            found += 1
            from = index + needle.length
        }
    }

    companion object {
        private const val ORIGIN = "https://lodev.org/etherealfarm/"
        private const val PRIMARY =
            "EFCASFAAAAAAAAAAAAAAAA"

        private val PAGE =
            """
            <!DOCTYPE html><html><head><title>Ethereal Farm v0.18.5</title></head><body>
            <script>
            window.localstorageNameHTML = 'ef_state';
            window.Ya = [];
            window.${'$'}N = false;
            window.E = {Vc:1700000000, Pk:500, Af:10, D:22, W:0, ci:3, sa:1, Ve:0, bi:0, wj:0, zj:0, paused:false};
            window.m = {Cg:function(){}, getTime:function(){ return 0; }};
            window.FY = true;
            window.EY = 0;
            window.hm = 0; window.mm = 0; window.nm = 0;
            function DN(state, callback) {
              var payload = '$PRIMARY';
              localStorage.setItem('ef_state', payload);
              callback(payload);
            }
            ${EtherealFarmAdapter.BUNDLE_SAVE}
            ${EtherealFarmAdapter.BUNDLE_GUARD}
            </script></body></html>
            """.trimIndent()

        private const val AMBIGUOUS_GUARD =
            "window.MZ2 = function MZ2(){return \$N?E.zj>0:E.sa>0||E.Ve>0||E.bi>0||E.ci>0||E.wj>0?!0:!1}; true"

        private const val DELAYED_SAVE =
            "window.DN = function(state, callback){ setTimeout(function(){ var payload = '$PRIMARY';" +
                " localStorage.setItem('ef_state', payload); callback(payload); }, 200); }; true"
    }
}
