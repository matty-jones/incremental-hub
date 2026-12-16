package com.example.hub

import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.hub.games.EnvelopeDecode
import com.example.hub.games.EtherealFarmAdapter
import com.example.hub.games.EtherealFarmProgress
import com.example.hub.games.EtherealFarmSave
import com.example.hub.games.PayloadDigest
import com.example.hub.games.RuntimeVerdict
import com.example.hub.games.SaveEnvelope
import com.example.hub.games.StorageSlot
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Versioned stand-in for Ethereal Farm's two-branch `loadFromLocalStorage`.
 * The failure branch leaves the primary key in place and replaces the live
 * state. Hub's production verdict has to reject that page.
 */
@RunWith(AndroidJUnit4::class)
class EtherealFarmLoadIntegrityTest {
    @Test
    fun loadedMemoryIsAcceptedAndAFreshImageWithTheSamePrimaryIsRejected() {
        val adapter = EtherealFarmAdapter()
        val primary = header(EtherealFarmProgress.ticksCode("500".toBigInteger()), 'A')
        val intended = SaveEnvelope.encode(
            listOf(
                StorageSlot(EtherealFarmSave.PRIMARY, primary),
                StorageSlot(
                    EtherealFarmProgress.KEY,
                    JSONObject()
                        .put("v", 2)
                        .put("sha256", PayloadDigest.sha256(primary))
                        .put("start", "1700000000")
                        .put("ticks", "500")
                        .put("runtime", "100")
                        .put("tree", "2")
                        .put("tree2", "0")
                        .put("planted", "3")
                        .put("resets", "0")
                        .put("paused", false)
                        .toString(),
                ),
            ),
        )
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
                web.loadDataWithBaseURL(ORIGIN, page(primary), "text/html", "utf-8", null)
            }
            val web = webRef.get()
            assertTrue(waitFor(web, "typeof window.SN === 'function' && window.E && window.E.Pk === 500"))
            val accepted = runBlocking { adapter.confirmNativeLoad(web, intended) }
            assertEquals(RuntimeVerdict.ACCEPTED, accepted)
            assertEquals("sidecar-SAME", adapter.lastRuntimeDecision?.reason)

            eval(web, "window.__failLoad = true; window.__loadFromLocalStorage(function(){}, function(){}); true")
            val after = eval(web, "localStorage.getItem('ef_state')")
            assertEquals(primary, unwrap(after))
            val rejected = runBlocking { adapter.confirmNativeLoad(web, intended) }
            assertEquals(RuntimeVerdict.REJECTED, rejected)
            assertFalse(adapter.lastRuntimeDecision?.reason.orEmpty().contains("corrupt"))
            val still = (SaveEnvelope.decode(intended, adapter.envelopePolicy()) as EnvelopeDecode.Ok)
                .bundle.slot(EtherealFarmSave.PRIMARY)!!.value
            assertEquals(primary, still)
            scenario.onActivity { web.destroy() }
        }
    }

    private fun waitFor(web: WebView, expression: String): Boolean {
        repeat(20) {
            if (unwrap(eval(web, expression)) == "true") return true
            Thread.sleep(100)
        }
        return false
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
            return text.substring(1, text.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        }
        return text
    }

    private fun header(ticksCode: Int, body: Char): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val version = 525445
        return "EF" +
            alphabet[(version shr 18) and 63] +
            alphabet[(version shr 12) and 63] +
            alphabet[(version shr 6) and 63] +
            alphabet[version and 63] +
            alphabet[ticksCode] +
            body.toString().repeat(15)
    }

    private fun page(primary: String): String = """
        <!DOCTYPE html><html><head><title>Ethereal Farm v0.18.5</title></head><body>
        <script>
        window.localstorageNameHTML = 'ef_state';
        window.E = {Vc:1700000000, Pk:500, Af:100, D:2, W:0, ci:3, sa:0, paused:false};
        window.m = {Cg:function(){}, getTime:function(){ return 0; }};
        window.FY = true; window.EY = 0; window.hm = 0; window.mm = 0; window.nm = 0;
        localStorage.setItem('ef_state', '$primary');
        function DN(state, callback) { callback(localStorage.getItem('ef_state')); }
        ${EtherealFarmAdapter.BUNDLE_SAVE}
        window.__failLoad = false;
        window.__loadFromLocalStorage = function(onSuccess, onFailure) {
          var saved = localStorage.getItem('ef_state');
          if (window.__failLoad) {
            window.E = {Vc:1700001000, Pk:0, Af:0, D:0, W:0, ci:0, sa:0, paused:false};
            var dialog = document.createElement('div');
            dialog.textContent = 'Loading failed. Copy the saves in the dialog for recovery.';
            dialog.style.width = '240px';
            dialog.style.height = '48px';
            document.body.appendChild(dialog);
            onFailure();
            return;
          }
          window.E = {Vc:1700000000, Pk:500, Af:100, D:2, W:0, ci:3, sa:0, paused:false};
          onSuccess(saved);
        };
        </script></body></html>
    """.trimIndent()

    companion object {
        private const val ORIGIN = "https://lodev.org/etherealfarm/"
    }
}
