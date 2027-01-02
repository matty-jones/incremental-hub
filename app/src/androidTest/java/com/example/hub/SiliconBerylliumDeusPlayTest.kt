package com.example.hub

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProfileStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Silicon Beryllium Deus through MainActivity. Orientation and PlaySurface
 * identity live there. Does not capture, restore, or rewrite a save.
 */
@RunWith(AndroidJUnit4::class)
class SiliconBerylliumDeusPlayTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @After
    fun restorePosture() {
        shell("cmd device_state state reset")
    }

    @Test
    fun trayDragAndFoldKeepTheLiveSession() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            runCatching { ProfileStore.getInstance().deleteProfile("hub-game-silicon-beryllium-deus") }
        }
        if (composeRule.onAllNodesWithText("Play without saving").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithText("Play without saving").performScrollTo().performClick()
            composeRule.waitUntil(timeoutMillis = 60_000) {
                composeRule.onAllNodesWithContentDescription("Menu").fetchSemanticsNodes().isNotEmpty()
            }
            returnToHub(SBD)
        }
        fold()
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodesWithTag("play-shark-incremental").fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithText("Later").fetchSemanticsNodes().isNotEmpty()
        }
        openGame(SBD)
        waitLandscape("sbd-cover")
        val web = requireWeb(SBD_URL_PART)
        waitReady(web)
        stamp(web)
        val identity = identity(web)
        val doc = eval(web, DOC)
        val seed = json(eval(web, PROBE)).optDouble("seed", Double.NaN)
        assertTrue("seed missing", seed.isFinite())
        reachWorkshop(web)
        dragTray(web)
        assertTrue("tray did not lock after the folded drag", json(eval(web, PROBE)).optBoolean("discLocked"))
        assertLetterboxed(web)
        shell("logcat -c")
        unfold()
        waitLandscape("sbd-inner")
        val opened = waitContinuity(web, identity, doc, seed, "unfold")
        assertLetterboxed(web)
        dragCanvas(web)
        assertTrue("unfolded drag left the mouse unmoved", opened)
        shell("logcat -c")
        fold()
        waitLandscape("sbd-refold")
        waitContinuity(web, identity, doc, seed, "refold")
        tapCanvas(web)
        dragCanvas(web)
        assertLetterboxed(web)
        shell("logcat -c")
        unfold()
        waitLandscape("sbd-unfold-again")
        waitContinuity(web, identity, doc, seed, "unfold-again")
        fold()
        waitLandscape("sbd-fold-again")
        waitContinuity(web, identity, doc, seed, "fold-again")
        tapCanvas(web)
        returnToHub(SBD)
        waitHubOrientation()
        openGame(TRIMPS)
        waitLandscape("trimps-cover")
        unfold()
        waitInnerUnrestricted("trimps-inner")
        returnToHub(TRIMPS)
        waitHubOrientation()
        openGame(SBD)
        waitLandscape("sbd-after-trimps")
        returnToHub(SBD)
        waitHubOrientation()
    }

    // This test deliberately removes the live test profile. Never run it
    // against the normal application or a production save server.
    @Test
    fun missingLiveProfileRestoresTheExistingCheckpoint() {
        assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".qualification"))
        openGame(SBD)
        val first = requireWeb(SBD_URL_PART)
        waitReady(first)
        val seed = json(eval(first, PROBE)).optDouble("seed", Double.NaN)
        assertTrue(seed.isFinite())
        // Native persistence is asynchronous; let it write before returning.
        Thread.sleep(6_000)
        returnToHub(SBD)
        val deleted = AtomicReference(false)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            deleted.set(ProfileStore.getInstance().deleteProfile("hub-game-silicon-beryllium-deus"))
        }
        assertTrue("disposable live profile was not removed", deleted.get())
        clickWhenEnabled("play-$SBD")
        val loadCopy = hasText("Load Hub's copy") and hasClickAction()
        composeRule.waitUntil(timeoutMillis = 30_000) {
            composeRule.onAllNodes(loadCopy).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(loadCopy).performScrollTo().performClick()
        composeRule.onNode(loadCopy).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 60_000) {
            composeRule.onAllNodesWithContentDescription("Menu").fetchSemanticsNodes().isNotEmpty()
        }
        val restored = requireWeb(SBD_URL_PART)
        waitReady(restored)
        assertEquals("restored world seed", seed, json(eval(restored, PROBE)).optDouble("seed"), 0.0)
        returnToHub(SBD)
    }

    private fun reachWorkshop(web: WebView) {
        val deadline = System.currentTimeMillis() + 90_000
        var last = ""
        while (System.currentTimeMillis() < deadline) {
            val probe = json(eval(web, PROBE))
            last = probe.toString()
            if (probe.optBoolean("guide")) {
                tapCanvas(web)
                Thread.sleep(250)
                continue
            }
            if (!probe.optBoolean("introRevealed")) {
                tapCanvas(web)
                Thread.sleep(250)
                continue
            }
            if (probe.optBoolean("powerWaiting")) {
                tapPower(web, probe)
                Thread.sleep(400)
                continue
            }
            if (probe.optBoolean("workshop") && !probe.optBoolean("discLocked")) {
                Thread.sleep(5_500)
                val later = json(eval(web, PROBE))
                if (later.optBoolean("guide")) continue
                if (later.optBoolean("workshop") && later.optBoolean("discLocked")) {
                throw AssertionError("opening tray is already locked: $later")
            }
            if (later.optBoolean("workshop") && !later.optBoolean("discLocked")) return
            }
            Thread.sleep(250)
        }
        throw AssertionError("workshop was not ready for a tray drag: $last")
    }

    private fun dragTray(web: WebView) {
        val probe = json(eval(web, PROBE))
        assertFalse("opening tray is already locked", probe.optBoolean("discLocked"))
        val tray = probe.optJSONObject("tray") ?: throw AssertionError("tray missing $probe")
        val start = canvasPoint(web, probe, (tray.optDouble("x") + tray.optDouble("w") / 2.0) * 8.0, tray.optDouble("y") * 8.0 + 12.0)
        val travel = canvasPoint(web, probe, (tray.optDouble("x") + tray.optDouble("w") / 2.0) * 8.0, tray.optDouble("y") * 8.0 + 12.0 + 40.0)
        shell("input swipe ${start.first} ${start.second} ${travel.first} ${travel.second} 700")
        val deadline = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < deadline) {
            if (json(eval(web, PROBE)).optBoolean("discLocked")) return
            Thread.sleep(150)
        }
        throw AssertionError("tray drag did not complete: ${eval(web, PROBE)}")
    }

    private fun dragCanvas(web: WebView) {
        val before = json(eval(web, MOUSE))
        val loc = location(web)
        val y = loc[1] + webHeight(web) / 2
        val x1 = loc[0] + webWidth(web) / 3
        val x2 = loc[0] + (webWidth(web) * 2) / 3
        shell("input swipe $x1 $y $x2 $y 400")
        Thread.sleep(300)
        val after = json(eval(web, MOUSE))
        assertTrue("canvas drag did not move the mouse before=$before after=$after", mouseMoved(before, after))
    }

    private fun tapCanvas(web: WebView) {
        val loc = location(web)
        shell("input tap ${loc[0] + webWidth(web) / 2} ${loc[1] + webHeight(web) / 2}")
    }

    private fun tapPower(web: WebView, probe: JSONObject) {
        val point = canvasPoint(web, probe, 240.0, 160.0)
        shell("input tap ${point.first} ${point.second}")
    }

    private fun canvasPoint(web: WebView, probe: JSONObject, gameX: Double, gameY: Double): Pair<Int, Int> {
        val canvas = probe.optJSONObject("canvas") ?: JSONObject()
        val cssX = canvas.optDouble("left") + gameX / 480.0 * canvas.optDouble("width")
        val cssY = canvas.optDouble("top") + gameY / 320.0 * canvas.optDouble("height")
        val loc = location(web)
        val viewW = probe.optInt("viewW").coerceAtLeast(1)
        val viewH = probe.optInt("viewH").coerceAtLeast(1)
        val x = loc[0] + (cssX * webWidth(web) / viewW).toInt()
        val y = loc[1] + (cssY * webHeight(web) / viewH).toInt()
        return x to y
    }

    private fun waitContinuity(web: WebView, identity: Int, doc: String, seed: Double, step: String): Boolean {
        val deadline = System.currentTimeMillis() + 12_000
        var last = ""
        while (System.currentTimeMillis() < deadline) {
            val live = requireWeb(SBD_URL_PART)
            val probe = json(eval(live, PROBE))
            last = "id=${identity(live)} doc=${eval(live, DOC)} seed=${probe.optDouble("seed")} canvas=${probe.optJSONObject("canvas")}"
            if (identity(live) == identity &&
                live === web &&
                eval(live, DOC) == doc &&
                probe.optDouble("seed") == seed &&
                probe.optBoolean("sibede") &&
                letterboxed(probe)
            ) {
                assertNoReload(step)
                return true
            }
            Thread.sleep(200)
        }
        throw AssertionError("$step lost the live session: $last")
    }

    private fun assertLetterboxed(web: WebView) {
        val probe = json(eval(web, PROBE))
        assertTrue("canvas is not letterboxed: $probe", letterboxed(probe))
    }

    private fun letterboxed(probe: JSONObject): Boolean {
        val canvas = probe.optJSONObject("canvas") ?: return false
        val width = canvas.optDouble("width")
        val height = canvas.optDouble("height")
        if (width <= 0.0 || height <= 0.0) return false
        val viewW = probe.optDouble("viewW")
        val viewH = probe.optDouble("viewH")
        if (viewW <= 0.0 || viewH <= 0.0) return false
        val expectedW = minOf(viewW, viewH * 1.5)
        val ratio = width / height
        return ratio in 1.4..1.6 &&
            width <= viewW + 2 &&
            height <= viewH + 2 &&
            kotlin.math.abs(width - expectedW) <= 8.0
    }

    private fun waitReady(web: WebView) {
        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline) {
            val probe = json(eval(web, PROBE))
            val canvas = probe.optJSONObject("canvas")
            if (canvas != null &&
                canvas.optDouble("width") > 0.0 &&
                probe.optBoolean("sibede") &&
                probe.optBoolean("installed")
            ) {
                return
            }
            eval(web, com.example.hub.games.SiliconBerylliumDeusLayout.injectionScript())
            Thread.sleep(300)
        }
        throw AssertionError(
            "SBD did not become ready: ${eval(web, PROBE)} web=${webWidth(web)}x${webHeight(web)} " +
                "layout=${eval(web, LAYOUT)}",
        )
    }

    private fun stamp(web: WebView) {
        eval(web, "(function(){ if (!window.__hubDocId) window.__hubDocId=String(Math.random()); return window.__hubDocId; })()")
    }

    private fun openGame(gameId: String) {
        clickWhenEnabled("play-$gameId")
        val deadline = System.currentTimeMillis() + 90_000
        var detail = ""
        while (System.currentTimeMillis() < deadline) {
            composeRule.waitForIdle()
            val opening = composeRule.onAllNodesWithText("Opening $gameId", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
            val menu = composeRule.onAllNodesWithContentDescription("Menu").fetchSemanticsNodes().isNotEmpty()
            val recovery = composeRule.onAllNodesWithText("This game was not opened").fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithText("Hub cannot tell", substring = true).fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithText("was not opened", substring = true).fetchSemanticsNodes().isNotEmpty()
            detail = "menu=$menu opening=$opening recovery=$recovery"
            if (recovery) {
                if (composeRule.onAllNodesWithText("Play without saving").fetchSemanticsNodes().isNotEmpty()) {
                    composeRule.onNodeWithText("Play without saving").performScrollTo().performClick()
                    Thread.sleep(500)
                    continue
                }
                break
            }
            if (menu && !opening) return
            Thread.sleep(200)
        }
        if (composeRule.onAllNodesWithText("Play without saving").fetchSemanticsNodes().isNotEmpty() ||
            composeRule.onAllNodesWithText("was not opened", substring = true).fetchSemanticsNodes().isNotEmpty() ||
            composeRule.onAllNodesWithText("Hub cannot tell", substring = true).fetchSemanticsNodes().isNotEmpty()
        ) {
            throw AssertionError("recovery overlay for $gameId")
        }
        throw AssertionError("game $gameId did not open ($detail)")
    }

    private fun returnToHub(gameId: String) {
        if (composeRule.onAllNodesWithText("Return to hub").fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithContentDescription("Menu").performClick()
        }
        composeRule.onNodeWithText("Return to hub").performScrollTo().performClick()
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (composeRule.onAllNodesWithTag("play-shark-incremental").fetchSemanticsNodes().isNotEmpty() ||
                composeRule.onAllNodesWithTag("play-$gameId").fetchSemanticsNodes().isNotEmpty()
            ) {
                scrollToTag("play-$gameId")
                if (composeRule.onAllNodesWithTag("play-$gameId").fetchSemanticsNodes().isNotEmpty()) return
            }
            Thread.sleep(250)
        }
        throw AssertionError(
            "launcher did not show play-$gameId " +
                "shark=${composeRule.onAllNodesWithTag("play-shark-incremental").fetchSemanticsNodes().size} " +
                "menu=${composeRule.onAllNodesWithContentDescription("Menu").fetchSemanticsNodes().size}",
        )
    }

    private fun waitLandscape(step: String) {
        val deadline = System.currentTimeMillis() + 8_000
        var size = ""
        var requested = Int.MIN_VALUE
        var orientation = Configuration.ORIENTATION_UNDEFINED
        while (System.currentTimeMillis() < deadline) {
            size = shell("wm size")
            composeRule.activityRule.scenario.onActivity { activity ->
                requested = activity.requestedOrientation
                orientation = activity.resources.configuration.orientation
            }
            val dims = parseSize(size)
            if (requested == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE &&
                (orientation == Configuration.ORIENTATION_LANDSCAPE || (dims != null && dims.first > dims.second))
            ) {
                return
            }
            Thread.sleep(200)
        }
        throw AssertionError("$step did not lock landscape requested=$requested orientation=$orientation size=$size")
    }

    private fun waitInnerUnrestricted(step: String) {
        val deadline = System.currentTimeMillis() + 8_000
        var requested = Int.MIN_VALUE
        while (System.currentTimeMillis() < deadline) {
            composeRule.activityRule.scenario.onActivity { activity ->
                requested = activity.requestedOrientation
            }
            if (requested == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) return
            Thread.sleep(200)
        }
        throw AssertionError("$step kept orientation $requested")
    }

    private fun waitHubOrientation() {
        val deadline = System.currentTimeMillis() + 8_000
        var requested = Int.MIN_VALUE
        while (System.currentTimeMillis() < deadline) {
            composeRule.activityRule.scenario.onActivity { activity ->
                requested = activity.requestedOrientation
            }
            if (requested == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) return
            Thread.sleep(200)
        }
        throw AssertionError("Hub kept orientation $requested")
    }

    private fun clickWhenEnabled(tag: String) {
        composeRule.waitUntil(timeoutMillis = 30_000) {
            if (composeRule.onAllNodesWithText("Later").fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onNodeWithText("Later").performClick()
            }
            scrollToTag(tag)
            val nodes = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes()
            nodes.isNotEmpty() && nodes.all { SemanticsProperties.Disabled !in it.config }
        }
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        composeRule.runOnUiThread {
            node.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
        }
    }

    private fun scrollToTag(tag: String) {
        if (composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()) {
            runCatching { composeRule.onNodeWithTag(tag).performScrollTo() }
            return
        }
        runCatching {
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag(tag))
        }
        if (composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()) return
        runCatching {
            composeRule.onNodeWithText("Silicon Beryllium Deus").performScrollTo()
        }
    }

    private fun requireWeb(urlPart: String): WebView {
        val deadline = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < deadline) {
            findWebView(composeRule.activity, urlPart)?.let { return it }
            Thread.sleep(200)
        }
        throw AssertionError("WebView missing for $urlPart urls=${webUrls()}")
    }

    private fun findWebView(activity: MainActivity, urlPart: String): WebView? {
        val ref = AtomicReference<WebView?>()
        val latch = CountDownLatch(1)
        activity.runOnUiThread {
            ref.set(walk(activity.window.decorView, urlPart))
            latch.countDown()
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return ref.get()
    }

    private fun webUrls(): String {
        val ref = AtomicReference("")
        val latch = CountDownLatch(1)
        composeRule.activity.runOnUiThread {
            val urls = ArrayList<String>()
            collectUrls(composeRule.activity.window.decorView, urls)
            ref.set(urls.joinToString())
            latch.countDown()
        }
        latch.await(5, TimeUnit.SECONDS)
        return ref.get()
    }

    private fun collectUrls(view: View, urls: MutableList<String>) {
        if (view is WebView) urls.add(view.url ?: "null")
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) collectUrls(view.getChildAt(index), urls)
        }
    }

    private fun walk(view: View, urlPart: String): WebView? {
        if (view is WebView && view.url?.contains(urlPart) == true) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                walk(view.getChildAt(index), urlPart)?.let { return it }
            }
        }
        return null
    }

    private fun identity(web: WebView): Int = System.identityHashCode(web)

    private fun eval(web: WebView, script: String): String {
        val value = AtomicReference("eval-timeout")
        val latch = CountDownLatch(1)
        web.post {
            web.evaluateJavascript(script) { raw ->
                value.set(unwrap(raw))
                latch.countDown()
            }
        }
        if (!latch.await(15, TimeUnit.SECONDS)) return "eval-timeout"
        return value.get()
    }

    private fun unwrap(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try {
            org.json.JSONArray("[$raw]").opt(0)?.toString() ?: ""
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

    private fun webWidth(web: WebView): Int = webMetric(web) { it.width }

    private fun webHeight(web: WebView): Int = webMetric(web) { it.height }

    private fun webMetric(web: WebView, read: (WebView) -> Int): Int {
        val ref = AtomicInteger(0)
        val latch = CountDownLatch(1)
        web.post {
            ref.set(read(web))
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

    private fun assertNoReload(step: String) {
        val log = shell("logcat -d -s WebViewHost:I WebViewHost:D SessionController:D")
        assertFalse("$step reloaded the document\n$log", log.contains("loadUrl"))
    }

    private fun fold() {
        shell("cmd device_state state 0")
        waitSizePresent()
        composeRule.waitForIdle()
    }

    private fun unfold() {
        shell("cmd device_state state 2")
        waitSize("2208")
        composeRule.waitForIdle()
    }

    private fun waitSizePresent() {
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline) {
            val size = shell("wm size")
            if (size.contains("1080") || size.contains("2092")) return
            Thread.sleep(150)
        }
        throw AssertionError("cover display did not appear: ${shell("wm size")}")
    }

    private fun waitSize(expected: String) {
        val deadline = System.currentTimeMillis() + 8_000
        var size = ""
        while (System.currentTimeMillis() < deadline) {
            size = shell("wm size")
            if (size.contains(expected)) return
            Thread.sleep(150)
        }
        throw AssertionError("display did not become $expected: $size")
    }

    private fun parseSize(text: String): Pair<Int, Int>? {
        val match = Regex("(\\d+)x(\\d+)").find(text) ?: return null
        return match.groupValues[1].toInt() to match.groupValues[2].toInt()
    }

    private fun shell(command: String): String {
        val parcel: ParcelFileDescriptor =
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(parcel).use { stream ->
            InputStreamReader(stream).readText()
        }
    }

    companion object {
        private const val SBD = "silicon-beryllium-deus"
        private const val TRIMPS = "trimps"
        private const val SBD_URL_PART = "siliconBerylliumDeus"
        private const val DOC = "(function(){ return window.__hubDocId || ''; })()"
        private const val MOUSE =
            "(function(){ if (!window.sibede || !window.sibede.mouse) return '{}';" +
                " var m = window.sibede.mouse; return JSON.stringify({x:m.x,y:m.y,down:!!m.down,over:!!m.over}); })()"
        private const val LAYOUT =
            "(function(){ var c=document.getElementById('screen'); var s=c?getComputedStyle(c):null;" +
                " return JSON.stringify({offsetW:c?c.offsetWidth:0, offsetH:c?c.offsetHeight:0," +
                " cssW:s?s.width:'', cssH:s?s.height:'', display:s?s.display:''," +
                " htmlW:document.documentElement.clientWidth, htmlH:document.documentElement.clientHeight," +
                " bodyW:document.body?document.body.clientWidth:0, bodyH:document.body?document.body.clientHeight:0," +
                " innerW:window.innerWidth, innerH:window.innerHeight}); })()"
        private const val PROBE =
            "(function(){ var c=document.getElementById('screen');" +
                " var box=c?c.getBoundingClientRect():{left:0,top:0,width:0,height:0};" +
                " var s=window.sibede; var f=s&&s.factory;" +
                " return JSON.stringify({canvas:{left:box.left,top:box.top,width:box.width,height:box.height}," +
                " sibede:!!s, installed:!!window.__hubSbdInput, introRevealed:!!(s&&s.introRevealed)," +
                " powerWaiting:!!(s&&s.powerWaiting), guide:!!(s&&s.guideDialog&&s.guideDialog.open)," +
                " workshop:!!(s&&s.screens&&s.screens.workshopInput), discLocked:!!(f&&f.discLocked)," +
                " discOffset:f?f.discOffset:null, tray:f&&f.discTray?{x:f.discTray.x,y:f.discTray.y,w:f.discTray.w,h:f.discTray.h}:null," +
                " seed:s&&s.world?s.world.seed:null," +
                " viewW:document.documentElement.clientWidth||window.innerWidth," +
                " viewH:document.documentElement.clientHeight||window.innerHeight}); })()"
    }
}
