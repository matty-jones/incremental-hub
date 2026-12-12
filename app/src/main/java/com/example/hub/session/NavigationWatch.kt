package com.example.hub.session

import org.json.JSONObject

/**
 * What a navigation probe can see without trusting a WebView completion callback.
 */
enum class NavigationObservation {
    BOOTSTRAP_VISIBLE,
    NAVIGATION_PENDING,
    GAME_LOADED_NOT_READY,
    JAVASCRIPT_UNAVAILABLE,
    JAVASCRIPT_TIMED_OUT,
    NATIVE_OFFLINE_COMPUTING,
    RENDERER_FAILED,
    PLAYABLE,
}

/**
 * Classifies a document probe. A JavaScript timeout is its own observation.
 * It does not mean the bootstrap page is still showing.
 */
object NavigationWatch {
    const val PENDING_BUDGET_MS = 8_000L
    const val READY_BUDGET_MS = 30_000L
    const val PROBE_INTERVAL_MS = 1_000L

    val PROBE: String =
        "(function(){" +
            " try {" +
            " var marker='';" +
            " try { marker=String(window.__hubStorageBootstrap||''); } catch (e) { marker='error'; }" +
            " var href=''; try { href=String(location.href||''); } catch (e) {}" +
            " var title=''; try { title=String(document.title||''); } catch (e) {}" +
            " var ready=''; try { ready=String(document.readyState||''); } catch (e) {}" +
            " var computing=false;" +
            " var nodes=document.body?document.body.querySelectorAll('div'):[];" +
            " for (var i=0;i<nodes.length && i<400;i++) {" +
            " var text=(nodes[i].innerText||'').replace(/\\s+/g,' ').trim();" +
            " if (text.length>24) continue;" +
            " if (text!=='Computing' && text!=='Computing Paused' && text.indexOf('Computing ')!==0) continue;" +
            " var rect=nodes[i].getBoundingClientRect();" +
            " if (rect.width>1 && rect.height>1) { computing=true; break; }" +
            " }" +
            " var children=document.body?document.body.childElementCount:0;" +
            " return JSON.stringify({marker:marker,href:href,title:title,ready:ready,computing:computing,children:children});" +
            " } catch (e) { return JSON.stringify({error:'unavailable'}); }" +
            "})()"

    fun classify(raw: String?, gameUrl: String, timedOut: Boolean): NavigationObservation {
        if (timedOut) return NavigationObservation.JAVASCRIPT_TIMED_OUT
        if (raw.isNullOrBlank()) return NavigationObservation.JAVASCRIPT_UNAVAILABLE
        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return NavigationObservation.JAVASCRIPT_UNAVAILABLE
        }
        if (json.optString("error") == "unavailable") return NavigationObservation.JAVASCRIPT_UNAVAILABLE
        if (json.optBoolean("computing")) return NavigationObservation.NATIVE_OFFLINE_COMPUTING
        val marker = json.optString("marker")
        val href = json.optString("href")
        if (StorageBootstrap.markerConfirms(marker) || StorageBootstrap.isBootstrapUrl(href)) {
            return NavigationObservation.BOOTSTRAP_VISIBLE
        }
        if (href.isBlank() || href == "about:blank") return NavigationObservation.NAVIGATION_PENDING
        val ready = json.optString("ready")
        val onGame = gameUrl.isNotBlank() && StorageBootstrap.navigationUrlKey(href) == StorageBootstrap.navigationUrlKey(gameUrl)
        if (onGame && (ready == "interactive" || ready == "complete")) {
            return NavigationObservation.GAME_LOADED_NOT_READY
        }
        return NavigationObservation.NAVIGATION_PENDING
    }

    fun statusText(observation: NavigationObservation): String = when (observation) {
        NavigationObservation.BOOTSTRAP_VISIBLE -> "Reading the saved game."
        NavigationObservation.NAVIGATION_PENDING -> "Loading the game."
        NavigationObservation.GAME_LOADED_NOT_READY -> "The game loaded and is not ready yet."
        NavigationObservation.JAVASCRIPT_UNAVAILABLE -> "JavaScript is not available yet."
        NavigationObservation.JAVASCRIPT_TIMED_OUT -> "JavaScript did not answer. Checking again."
        NavigationObservation.NATIVE_OFFLINE_COMPUTING -> "The game is computing offline progress."
        NavigationObservation.RENDERER_FAILED -> "The page renderer stopped."
        NavigationObservation.PLAYABLE -> "The game is ready."
    }

    fun failureNote(observation: NavigationObservation): String = when (observation) {
        NavigationObservation.GAME_LOADED_NOT_READY ->
            "The game loaded but did not become ready. The page was not reloaded."
        NavigationObservation.JAVASCRIPT_TIMED_OUT, NavigationObservation.JAVASCRIPT_UNAVAILABLE ->
            "JavaScript did not answer after the page was requested. The save was not changed."
        NavigationObservation.NATIVE_OFFLINE_COMPUTING ->
            "The game is still computing offline progress. The page was not reloaded."
        NavigationObservation.RENDERER_FAILED ->
            "The page renderer stopped. The save was not changed."
        NavigationObservation.BOOTSTRAP_VISIBLE, NavigationObservation.NAVIGATION_PENDING ->
            "The game page did not finish loading. The save was not changed."
        NavigationObservation.PLAYABLE ->
            "The game is ready."
    }

    fun canReload(observation: NavigationObservation): Boolean = when (observation) {
        NavigationObservation.BOOTSTRAP_VISIBLE,
        NavigationObservation.NAVIGATION_PENDING,
        NavigationObservation.JAVASCRIPT_UNAVAILABLE,
        NavigationObservation.JAVASCRIPT_TIMED_OUT,
        -> true
        else -> false
    }
}
