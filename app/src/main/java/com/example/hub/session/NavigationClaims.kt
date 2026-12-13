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
    val documentToken: String = "",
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
 * Attributes a WebView callback. The same URL is not document identity: a
 * finish that arrives before the newest same-URL claim has started belongs
 * to the previous claim that already started. Two started claims for that
 * URL are advisory and do not finalise either document.
 */
fun attributeNavigation(claims: List<NavClaim>, url: String, event: NavEvent): NavAttribution {
    val key = StorageBootstrap.navigationUrlKey(url)
    if (key.isBlank() || key == "about:blank") {
        return NavAttribution(null, "blank")
    }
    if (claims.isEmpty()) return NavAttribution(null, "no-claim")
    val same = claims.filter { StorageBootstrap.navigationUrlKey(it.url) == key }
    if (same.isEmpty()) return NavAttribution(null, "no-claim")
    val newestId = claims.maxOf { it.navigationId }
    if (event == NavEvent.FINISHED) {
        val newestSame = same.last()
        if (!newestSame.started && !newestSame.committed) {
            val previous = same.lastOrNull { claim ->
                claim.navigationId < newestSame.navigationId &&
                    (claim.started || claim.committed) &&
                    !claim.finished
            }
            if (previous != null) return accepted(previous, event)
        }
        val open = same.filter { (it.started || it.committed) && !it.finished }
        if (open.size > 1) return NavAttribution(null, "ambiguous-finish")
        val target = if (open.size == 1) open.first() else newestSame
        if (target.navigationId != newestId) {
            return NavAttribution(null, "stale-navigation id=${target.navigationId} current=$newestId")
        }
        if (target.finished) return NavAttribution(null, "duplicate-finished")
        return accepted(target, event)
    }
    val match = same.last()
    if (match.navigationId != newestId) {
        return NavAttribution(null, "stale-navigation id=${match.navigationId} current=$newestId")
    }
    val duplicate = when (event) {
        NavEvent.STARTED -> match.started
        NavEvent.COMMITTED -> match.committed
        NavEvent.FINISHED -> match.finished
    }
    if (duplicate) return NavAttribution(null, "duplicate-${event.name.lowercase()}")
    return accepted(match, event)
}

private fun accepted(match: NavClaim, event: NavEvent): NavAttribution {
    val updated = when (event) {
        NavEvent.STARTED -> match.copy(started = true)
        NavEvent.COMMITTED -> match.copy(started = true, committed = true)
        NavEvent.FINISHED -> match.copy(started = true, finished = true)
    }
    return NavAttribution(updated, null)
}
