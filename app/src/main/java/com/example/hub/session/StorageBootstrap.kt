package com.example.hub.session

import com.example.hub.games.SaveEnvelope
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/**
 * Same-origin page served in place of the game so storage can be read or
 * written before the game's scripts run. The page does not load the game.
 *
 * The synthetic URL is on the game's origin and is not the launch URL.
 * Only that exact main-frame request is intercepted.
 */
object StorageBootstrap {
    const val MARKER = "__hubStorageBootstrap"
    const val BOOTSTRAP_SEGMENT = "/__ih/bootstrap/"

    /**
     * True when [marker] is one this page sets after a successful peek, write,
     * or rollback. `error` is not success: a later finish-ignore check uses it
     * only to recognize that the bootstrap document is still showing.
     */
    fun markerConfirms(marker: String?): Boolean =
        marker == "peek" || marker == "write" || marker == "rollback"

    fun isBootstrapUrl(url: String): Boolean = url.contains(BOOTSTRAP_SEGMENT)

    fun navigationUrlKey(url: String): String = url.substringBefore('#').trimEnd('/')

    fun bootstrapUrl(gameUrl: String, kind: DocumentKind, navigationId: Long): String? {
        if (gameUrl.isBlank() || kind == DocumentKind.GAME) return null
        val name = when (kind) {
            DocumentKind.BOOTSTRAP_PEEK -> "peek"
            DocumentKind.BOOTSTRAP_WRITE -> "write"
            DocumentKind.BOOTSTRAP_ROLLBACK -> "rollback"
            DocumentKind.GAME -> return null
        }
        val base = gameUrl.substringBefore('#').trimEnd('/')
        return "$base$BOOTSTRAP_SEGMENT$name/$navigationId"
    }

    fun matchesLaunch(requestUrl: String, launchUrl: String): Boolean {
        if (launchUrl.isBlank()) return false
        return navigationUrlKey(requestUrl) == navigationUrlKey(launchUrl)
    }

    fun document(phase: DocumentPhase, storageKey: String, payload: String?): String {
        if (usesIndexedDb(storageKey)) {
            val marker = when (phase) {
                DocumentPhase.PEEK, DocumentPhase.GAME -> "peek"
                DocumentPhase.WRITE -> "write"
                DocumentPhase.ROLLBACK -> "rollback"
            }
            val peek = phase == DocumentPhase.PEEK || phase == DocumentPhase.GAME
            val action = com.example.hub.games.SiliconBerylliumDeusSave.bootstrapScript(peek, marker, payload)
            return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body><script>$action</script></body></html>"
        }
        val action = when (phase) {
            DocumentPhase.PEEK, DocumentPhase.GAME -> "window.$MARKER='peek';"
            DocumentPhase.WRITE -> writeBody(storageKey, payload, "write")
            DocumentPhase.ROLLBACK -> writeBody(storageKey, payload, "rollback")
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body><script>$action</script></body></html>"
    }

    fun usesIndexedDb(storageKey: String): Boolean =
        storageKey == com.example.hub.games.SiliconBerylliumDeusSave.STORAGE_KEY

    /**
     * Serves the bootstrap document only for the spec's synthetic main-frame URL.
     * The real launch URL is never intercepted.
     */
    fun shouldServe(spec: NavigationSpec, requestUrl: String, mainFrame: Boolean): Boolean {
        if (!mainFrame) return false
        if (spec.document == DocumentKind.GAME) return false
        val synthetic = spec.syntheticUrl ?: return false
        return navigationUrlKey(requestUrl) == navigationUrlKey(synthetic)
    }

    private fun writeBody(storageKey: String, payload: String?, marker: String): String {
        if (payload != null && SaveEnvelope.looksLikeEnvelope(payload)) {
            val quoted = JSONObject.quote(payload)
            return "var envelope=JSON.parse($quoted);var entries=envelope.entries;" +
                "for(var i=0;i<entries.length;i++){var entry=entries[i];" +
                "if(!Object.prototype.hasOwnProperty.call(entry,'value'))localStorage.removeItem(entry.name);" +
                "else localStorage.setItem(entry.name, entry.value);}" +
                "window.$MARKER='$marker';"
        }
        return writeAction(JSONObject.quote(storageKey), payload, marker)
    }

    private fun writeAction(quotedKey: String, payload: String?, marker: String): String {
        val write = if (payload == null) {
            "localStorage.removeItem($quotedKey);"
        } else {
            "localStorage.setItem($quotedKey, ${JSONObject.quote(payload)});"
        }
        return write + "window.$MARKER='$marker';"
    }
}

enum class DocumentKind {
    BOOTSTRAP_PEEK,
    BOOTSTRAP_WRITE,
    BOOTSTRAP_ROLLBACK,
    GAME,
}

enum class DocumentPhase {
    PEEK,
    WRITE,
    ROLLBACK,
    GAME,
}

fun DocumentPhase.toKind(): DocumentKind = when (this) {
    DocumentPhase.PEEK -> DocumentKind.BOOTSTRAP_PEEK
    DocumentPhase.WRITE -> DocumentKind.BOOTSTRAP_WRITE
    DocumentPhase.ROLLBACK -> DocumentKind.BOOTSTRAP_ROLLBACK
    DocumentPhase.GAME -> DocumentKind.GAME
}

fun DocumentKind.toPhase(): DocumentPhase = when (this) {
    DocumentKind.BOOTSTRAP_PEEK -> DocumentPhase.PEEK
    DocumentKind.BOOTSTRAP_WRITE -> DocumentPhase.WRITE
    DocumentKind.BOOTSTRAP_ROLLBACK -> DocumentPhase.ROLLBACK
    DocumentKind.GAME -> DocumentPhase.GAME
}

/**
 * Immutable description of the navigation the WebView should perform.
 * Request interception reads one snapshot and uses it for both the decision
 * and the HTML.
 */
data class NavigationSpec(
    val navigationId: Long = 0,
    val sessionId: String = "",
    val webViewGeneration: Int = 0,
    val navigationEpoch: Int = 0,
    val loadToken: Int = 0,
    val document: DocumentKind = DocumentKind.BOOTSTRAP_PEEK,
    val syntheticUrl: String? = null,
    val gameUrl: String = "",
    val storageKey: String = "",
    val payload: String? = null,
) {
    val phase: DocumentPhase get() = document.toPhase()

    val targetUrl: String
        get() = if (document == DocumentKind.GAME || syntheticUrl.isNullOrBlank()) gameUrl else syntheticUrl
}

/**
 * Publishes one [NavigationSpec] at a time. Field setters each publish a
 * complete snapshot so interception never mixes fields from two specs.
 */
class DocumentGate {
    private val published = AtomicReference(NavigationSpec())

    fun current(): NavigationSpec = published.get()

    fun publish(spec: NavigationSpec) {
        published.set(spec)
    }

    fun edit(block: (NavigationSpec) -> NavigationSpec): NavigationSpec {
        while (true) {
            val current = published.get()
            val next = block(current)
            if (published.compareAndSet(current, next)) return next
        }
    }

    var phase: DocumentPhase
        get() = current().phase
        set(value) {
            edit { current ->
                val kind = value.toKind()
                val nextId = current.navigationId + 1
                current.copy(
                    navigationId = nextId,
                    document = kind,
                    syntheticUrl = syntheticFor(current.gameUrl, kind, nextId),
                    payload = if (kind == DocumentKind.BOOTSTRAP_PEEK || kind == DocumentKind.GAME) null else current.payload,
                )
            }
        }

    var storageKey: String
        get() = current().storageKey
        set(value) {
            edit { it.copy(storageKey = value) }
        }

    var payload: String?
        get() = current().payload
        set(value) {
            edit { it.copy(payload = value) }
        }

    var launchUrl: String
        get() = current().gameUrl
        set(value) {
            edit { current ->
                val nextId = current.navigationId + 1
                current.copy(
                    navigationId = nextId,
                    gameUrl = value,
                    syntheticUrl = syntheticFor(value, current.document, nextId),
                )
            }
        }

    private fun syntheticFor(gameUrl: String, kind: DocumentKind, navigationId: Long): String? =
        StorageBootstrap.bootstrapUrl(gameUrl, kind, navigationId)
}
