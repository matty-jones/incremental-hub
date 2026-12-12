package com.example.hub.session

/**
 * One requested document load. Callbacks copy the claim that was current when
 * [android.webkit.WebView.loadUrl] ran. They do not read a later slot.
 */
data class NavClaim(
    val navigationId: Long,
    val loadToken: Int,
    val navigationEpoch: Int,
    val webViewGeneration: Int,
    val url: String,
    val document: String,
    val started: Boolean = false,
    val committed: Boolean = false,
    val finished: Boolean = false,
)

enum class NavEvent {
    STARTED,
    COMMITTED,
    FINISHED,
}

data class NavAttribution(
    val claim: NavClaim?,
    val staleReason: String?,
)

/**
 * Accepts the newest claim whose URL matches [url] and has not already
 * delivered [event]. An older claim is stale once a newer navigation exists.
 */
fun attributeNavigation(claims: List<NavClaim>, url: String, event: NavEvent): NavAttribution {
    val key = StorageBootstrap.navigationUrlKey(url)
    if (key.isBlank() || key == "about:blank") {
        return NavAttribution(null, "blank")
    }
    if (claims.isEmpty()) return NavAttribution(null, "no-claim")
    val newestId = claims.maxOf { it.navigationId }
    val match = claims.lastOrNull { StorageBootstrap.navigationUrlKey(it.url) == key }
        ?: return NavAttribution(null, "no-claim")
    if (match.navigationId != newestId) {
        return NavAttribution(null, "stale-navigation id=${match.navigationId} current=$newestId")
    }
    val duplicate = when (event) {
        NavEvent.STARTED -> match.started
        NavEvent.COMMITTED -> match.committed
        NavEvent.FINISHED -> match.finished
    }
    if (duplicate) return NavAttribution(null, "duplicate-${event.name.lowercase()}")
    val updated = when (event) {
        NavEvent.STARTED -> match.copy(started = true)
        NavEvent.COMMITTED -> match.copy(started = true, committed = true)
        NavEvent.FINISHED -> match.copy(started = true, finished = true)
    }
    return NavAttribution(updated, null)
}
