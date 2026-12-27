package com.example.hub

import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.hub.games.EtherealFarmAdapter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs the production capture script against a local page. The live site is
 * covered by [EtherealFarmQualificationTest].
 */
@RunWith(AndroidJUnit4::class)
class EtherealFarmCaptureContractTest {
    @Test
    fun uniqueSavePersistedFallbackAndComputingDeferral() {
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
            assertTrue(waitFor(web, "window.localstorageNameHTML === 'ef_state' && typeof TN === 'function'"))
            val captured = json(eval(web, EtherealFarmAdapter.JS_CAPTURE))
            assertEquals(captured.toString(), true, captured.getBoolean("ok"))
            assertEquals(false, captured.getBoolean("persistedOnly"))
            assertEquals("sync", captured.getString("callback"))
            assertTrue(captured.getJSONObject("keys").getString("ef_state").startsWith("EF"))

            eval(web, DELAYED_SAVE)
            val pending = json(eval(web, EtherealFarmAdapter.JS_CAPTURE))
            assertEquals(true, pending.optBoolean("pending"))
            val completed = json(waitStatus(web))
            assertEquals(false, completed.getBoolean("persistedOnly"))
            assertEquals("async", completed.getString("callback"))

            eval(web, "window.TN = function(){}; localStorage.setItem('ef_state', '$PRIMARY'); true")
            val persisted = json(eval(web, EtherealFarmAdapter.JS_CAPTURE))
            assertEquals(persisted.toString(), true, persisted.optBoolean("persistedOnly"))
            assertEquals(PRIMARY, persisted.getJSONObject("keys").getString("ef_state"))

            eval(web, COMPUTING)
            val deferred = json(eval(web, EtherealFarmAdapter.JS_CAPTURE))
            assertEquals("computing", deferred.getString("reason"))
            assertEquals(false, deferred.getBoolean("ok"))

            val stored = json(eval(web, EtherealFarmAdapter.JS_PERSISTED_READ))
            assertEquals(true, stored.getBoolean("persistedOnly"))
            assertTrue(stored.getJSONObject("keys").getString("ef_state").startsWith("EF"))
            scenario.onActivity { web.destroy() }
        }
    }

    private fun waitFor(web: WebView, expression: String): Boolean {
        repeat(40) {
            if (unwrap(eval(web, expression)) == "true") return true
            Thread.sleep(100)
        }
        return false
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

    companion object {
        private const val ORIGIN = "https://lodev.org/etherealfarm/"
        private const val PRIMARY =
            "EFCASFAAAAAAAAAAAAAAAA"

        private val PAGE =
            """
            <!DOCTYPE html><html><head><title>Ethereal Farm v0.18.5b</title></head><body>
            <script>
            window.localstorageNameHTML = 'ef_state';
            window.m = {Cg:function(){}, getTime:function(){ return 0; }};
            window.GY = true;
            window.FY = 0;
            window.hm = 0; window.mm = 0; window.nm = 0;
            function EN(state, callback) {
              var payload = '$PRIMARY';
              localStorage.setItem('ef_state', payload);
              callback(payload);
            }
            function TN(a){EN(F,function(b){m.Cg(b,hm);if(!GY){var d=m.getTime();if(d>FY+86400){var e=Math.floor(d/86400)%2;e==0&&m.Cg(b,mm);e==1&&m.Cg(b,nm);FY=d}}a&&a(b)})}
            var F = {};
            </script></body></html>
            """.trimIndent()

        private const val DELAYED_SAVE =
            "window.EN = function(state, callback){ setTimeout(function(){ var payload = '$PRIMARY';" +
                " localStorage.setItem('ef_state', payload); callback(payload); }, 200); }; true"

        private const val COMPUTING =
            "var node = document.createElement('div'); node.textContent = 'Computing';" +
                " node.style.width = '80px'; node.style.height = '24px'; document.body.appendChild(node); true"
    }
}
