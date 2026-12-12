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
}
