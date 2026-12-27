package com.example.hub

import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.hub.games.EnvelopeDecode
import com.example.hub.games.EtherealFarmAdapter
import com.example.hub.games.EtherealFarmProgress
import com.example.hub.games.EtherealFarmSave
import com.example.hub.games.RuntimeVerdict
import com.example.hub.games.SaveEnvelope
import com.example.hub.games.StorageSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Failed native load evidence on a local page. A functioning document with the
 * checkpoint still in storage is accepted without reading minified counters.
 */
@RunWith(AndroidJUnit4::class)
class EtherealFarmLoadIntegrityTest {
    @Test
    fun storedCheckpointIsAcceptedAndAFailedLoadKeepsThePrimary() {
        val adapter = EtherealFarmAdapter()
        val primary = header(EtherealFarmProgress.ticksCode("500".toBigInteger()), 'A')
        val intended = SaveEnvelope.encode(
            listOf(StorageSlot(EtherealFarmSave.PRIMARY, primary)),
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
            eval(web, EtherealFarmAdapter.JS_BOOT_OBSERVER)
            assertTrue(waitFor(web, "document.getElementById('settings_button') !== null"))
            val accepted = runBlocking {
                withContext(Dispatchers.Main) { adapter.confirmNativeLoad(web, intended) }
            }
            assertEquals(RuntimeVerdict.ACCEPTED, accepted)

            eval(web, "window.__failLoad = true; window.__showFailure(); true")
            assertTrue(waitFor(web, "document.body && document.body.innerText.indexOf('Loading failed') >= 0"))
            val after = eval(web, "localStorage.getItem('ef_state')")
            assertEquals(primary, unwrap(after))
            val evidence = eval(web, EtherealFarmAdapter.JS_LOAD_EVIDENCE)
            val rejected = runBlocking {
                withContext(Dispatchers.Main) { adapter.confirmNativeLoad(web, intended) }
            }
            assertEquals(evidence, RuntimeVerdict.REJECTED, rejected)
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
        <!DOCTYPE html><html><head><title>Ethereal Farm v0.18.5b</title></head><body>
        <button id="settings_button" style="width:25px;height:25px">s</button>
        <div role="cell" style="width:32px;height:32px">tile</div>
        <script>
        window.localstorageNameHTML = 'ef_state';
        localStorage.setItem('ef_state', '$primary');
        window.__showFailure = function() {
          var dialog = document.createElement('div');
          dialog.textContent = 'Loading failed. Copy the saves in the dialog for recovery.';
          dialog.style.width = '240px';
          dialog.style.height = '48px';
          document.body.appendChild(dialog);
        };
        </script></body></html>
    """.trimIndent()

    companion object {
        private const val ORIGIN = "https://lodev.org/etherealfarm/"
    }
}
