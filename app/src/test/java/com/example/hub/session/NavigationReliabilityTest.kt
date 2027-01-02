package com.example.hub.session

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NavigationReliabilityTest {
    @Test
    fun staleAndDuplicateClaimsDoNotReplaceTheNewestNavigation() {
        val first = NavClaim(
            navigationId = 1,
            loadToken = 1,
            navigationEpoch = 0,
            webViewGeneration = 0,
            url = "https://lodev.org/etherealfarm/__ih/bootstrap/peek/1",
            document = "peek",
        )
        val second = NavClaim(
            navigationId = 2,
            loadToken = 2,
            navigationEpoch = 0,
            webViewGeneration = 0,
            url = "https://lodev.org/etherealfarm/",
            document = "game",
        )
        val claims = listOf(first, second)
        val stale = attributeNavigation(claims, first.url, NavEvent.FINISHED)
        assertNull(stale.claim)
        assertTrue(stale.staleReason!!.contains("stale-navigation"))
        val finished = attributeNavigation(claims, second.url, NavEvent.FINISHED)
        assertEquals(2L, finished.claim!!.navigationId)
        assertNull(finished.staleReason)
        val again = attributeNavigation(listOf(finished.claim), second.url, NavEvent.FINISHED)
        assertNull(again.claim)
        assertEquals("duplicate-finished", again.staleReason)
        val lateStart = attributeNavigation(
            listOf(second.copy(navigationId = 1), second),
            second.url,
            NavEvent.STARTED,
        )
        assertEquals(2L, lateStart.claim!!.navigationId)
    }

    @Test
    fun probeTimeoutIsNotTreatedAsTheBootstrapPage() {
        val game = "https://lodev.org/etherealfarm/"
        assertEquals(
            NavigationObservation.JAVASCRIPT_TIMED_OUT,
            NavigationWatch.classify(raw = null, gameUrl = game, timedOut = true),
        )
        assertEquals(
            NavigationObservation.BOOTSTRAP_VISIBLE,
            NavigationWatch.classify(
                JSONObject().put("marker", "peek").put("href", game).toString(),
                game,
                timedOut = false,
            ),
        )
        assertEquals(
            NavigationObservation.GAME_LOADED_NOT_READY,
            NavigationWatch.classify(
                JSONObject().put("href", game).put("ready", "complete").put("title", "Ethereal Farm").toString(),
                game,
                timedOut = false,
            ),
        )
        assertEquals(
            NavigationObservation.NATIVE_OFFLINE_COMPUTING,
            NavigationWatch.classify(
                JSONObject().put("href", game).put("ready", "complete").put("computing", true).toString(),
                game,
                timedOut = false,
            ),
        )
        assertTrue(NavigationWatch.canReload(NavigationObservation.BOOTSTRAP_VISIBLE))
        assertTrue(!NavigationWatch.canReload(NavigationObservation.NATIVE_OFFLINE_COMPUTING))
        assertTrue(!NavigationWatch.canReload(NavigationObservation.PLAYABLE))
        assertEquals(
            NavigationObservation.JAVASCRIPT_UNAVAILABLE,
            NavigationWatch.classify(raw = null, gameUrl = game, timedOut = false),
        )
    }

    @Test
    fun committedLoadingDocumentIsNotAnUncommittedNavigation() {
        val game = "https://lodev.org/etherealfarm/"
        val loading = JSONObject()
            .put("href", game)
            .put("ready", "loading")
            .put("prefix", false)
            .put("button", false)
            .put("render", 0)
            .put("children", 1)
            .toString()
        assertEquals(
            NavigationObservation.DOCUMENT_LOADING,
            NavigationWatch.classify(loading, game, timedOut = false, committed = true),
        )
        assertEquals(
            NavigationObservation.NAVIGATION_PENDING,
            NavigationWatch.classify(loading, game, timedOut = false, committed = false),
        )
        assertTrue(!NavigationWatch.canReload(NavigationObservation.DOCUMENT_LOADING))
        val visible = JSONObject(loading).put("button", true).put("render", 2).toString()
        assertEquals(
            NavigationObservation.DOCUMENT_LOADING,
            NavigationWatch.classify(visible, game, timedOut = false, committed = true),
        )
        assertTrue(NavigationWatch.scriptFailed(
            JSONObject(loading).put("errors", org.json.JSONArray().put("Missing script")).toString(),
        ))
        assertTrue(!NavigationWatch.scriptFailed(visible))
    }

    @Test
    fun optionalResourceErrorsAreNotExecutionErrors() {
        val probe = """{"errors":[""],"resourceErrors":["SCRIPT","LINK"],"scripts":[{"outcome":"error","tag":"script"}],"resources":[{"status":404},{"status":503}]}"""
        assertTrue(!NavigationWatch.scriptFailed(probe))
        assertTrue(NavigationWatch.summarise(probe, 1, "value", true).contains("resourceErrors=2"))
        assertTrue(NavigationWatch.scriptFailed("""{"errors":["","ReferenceError: x"]}"""))
        assertTrue(NavigationWatch.scriptFailed("""{"rejections":["Error: initialisation failed"]}"""))
    }

    @Test
    fun finishBeforeStartStaysWithThePreviousSameUrlClaim() {
        val game = "https://lodev.org/etherealfarm/"
        val first = NavClaim(
            navigationId = 3,
            loadToken = 1,
            navigationEpoch = 0,
            webViewGeneration = 0,
            url = game,
            document = "game",
            documentToken = "3t1",
            started = true,
            committed = true,
        )
        val second = NavClaim(
            navigationId = 4,
            loadToken = 2,
            navigationEpoch = 0,
            webViewGeneration = 0,
            url = game,
            document = "game",
            documentToken = "4t2",
        )
        val finished = attributeNavigation(listOf(first, second), game, NavEvent.FINISHED)
        assertEquals(3L, finished.claim!!.navigationId)
        assertTrue(finished.claim.finished)
        assertEquals("3t1", finished.claim.documentToken)
        val started = attributeNavigation(listOf(finished.claim, second), game, NavEvent.STARTED)
        assertEquals(4L, started.claim!!.navigationId)
        assertTrue(started.claim.started)
        assertTrue(!started.claim.finished)
        val ambiguous = attributeNavigation(
            listOf(first, second.copy(started = true, committed = true)),
            game,
            NavEvent.FINISHED,
        )
        assertNull(ambiguous.claim)
        assertEquals("ambiguous-finish", ambiguous.staleReason)
    }

    @Test
    fun diagnosticRingKeepsEarlierFailures() {
        val dir = File.createTempFile("hub-diagnostics", "").apply {
            delete()
            mkdirs()
        }
        try {
            val history = DiagnosticHistory(dir)
            repeat(10) { index ->
                history.store("report-$index " + "x".repeat(index))
            }
            assertEquals(DiagnosticHistory.LIMIT, history.all().size)
            assertTrue(history.latest()!!.startsWith("report-9"))
            assertTrue(history.all().none { it.startsWith("report-0") })
            val huge = "y".repeat(DiagnosticHistory.MAX_CHARS + 20)
            history.store(huge)
            assertEquals(DiagnosticHistory.MAX_CHARS, history.latest()!!.length)
            assertNotNull(history.latest())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun resourceSummaryKeepsRevalidationSizeAndStatus() {
        val resources = org.json.JSONArray()
            .put(
                JSONObject()
                    .put("name", "https://lodev.org/etherealfarm/minified.js?v=20261108")
                    .put("kind", "script")
                    .put("status", 304)
                    .put("start", 10)
                    .put("responseStart", 90)
                    .put("responseEnd", 95)
                    .put("duration", 85)
                    .put("transfer", 300)
                    .put("encoded", 300)
                    .put("decoded", 1_157_326)
                    .put("delivery", "cache"),
            )
        val raw = JSONObject()
            .put("ready", "loading")
            .put("href", "https://lodev.org/etherealfarm/")
            .put("resources", resources)
            .put("scripts", org.json.JSONArray().put(JSONObject().put("src", "minified.js?v=20261108").put("outcome", "seen")))
            .toString()
        val summary = NavigationWatch.summarise(raw, evalMs = 8, callback = "ok", committed = true)
        assertTrue(summary.contains("status=304"))
        assertTrue(summary.contains("decoded=1157326"))
        assertTrue(summary.contains("transfer=300"))
        assertTrue(summary.contains("minified.js"))
    }
}
