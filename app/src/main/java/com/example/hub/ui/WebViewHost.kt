package com.example.hub.ui

import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.Profile
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.hub.games.DocumentLayout
import com.example.hub.games.EtherealFarmAdapter
import com.example.hub.games.SharkLayout
import com.example.hub.games.SiliconBerylliumDeusLayout
import com.example.hub.games.SiliconBerylliumDeusSave
import com.example.hub.games.TrimpsLayout
import com.example.hub.games.unwrapJsResult
import com.example.hub.session.DiagnosticSeverity
import com.example.hub.session.DocumentGate
import com.example.hub.session.NavClaim
import com.example.hub.session.NavEvent
import com.example.hub.session.NavigationWatch
import com.example.hub.session.SessionState
import com.example.hub.session.StorageBootstrap
import com.example.hub.session.attributeNavigation
import com.example.hub.session.classifyResourceFailure
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

private const val TAG = "WebViewHost"

internal fun shouldCreateWebView(state: SessionState): Boolean =
    state !is SessionState.Closed &&
        state !is SessionState.Closing &&
        state !is SessionState.RecoveryRequired

internal fun shouldNavigate(profileName: String?, launchUrl: String?): Boolean =
    !profileName.isNullOrBlank() && !launchUrl.isNullOrBlank()

internal fun isMainFrameRequest(request: WebResourceRequest): Boolean = request.isForMainFrame

/**
 * Hosts one WebView for the active session.
 *
 * Each [WebView.loadUrl] appends a [NavClaim] before navigation starts.
 * Page callbacks attribute that claim. A later load does not relabel an older callback.
 */
@Composable
fun WebViewHost(
    gameId: String,
    launchUrl: String?,
    state: SessionState,
    profile: Profile?,
    reloadEpoch: Int,
    loadToken: Int,
    textZoomPercent: Int,
    pageZoomPercent: Int,
    pageScaleMode: PageScaleMode,
    presentationEpoch: Int,
    navigationEpoch: Int,
    documentGate: DocumentGate,
    onTakeRetained: () -> WebView?,
    onWebViewCreated: (WebView) -> Unit,
    onPageFinished: (url: String, finishToken: Int, navigationEpoch: Int, navigationId: Long) -> Unit,
    onNavigationTrace: (String) -> Unit,
    onMainFrameError: (String) -> Unit,
    onResourceDiagnostic: (DiagnosticSeverity, String) -> Unit,
    onExplicitLoad: (String) -> Unit,
    onRendererGone: (String) -> Unit,
    onConsoleMessage: (String) -> Unit,
    onPresentation: (PresentationAck) -> Unit,
    onRelease: (WebView) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!shouldCreateWebView(state)) {
        Log.d(TAG, "WebViewHost: no WebView for state=$state gameId=$gameId")
        return
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val retained = onTakeRetained()
            if (retained != null) {
                (retained.context as? MutableContextWrapper)?.baseContext = ctx
                ensureLayoutListener(retained)
                if (isSbdUrl(launchUrl) || gameId == SiliconBerylliumDeusSave.GAME_ID) {
                    prepareSbdViewport(retained)
                }
                bindSbdTouch(retained, gameId, launchUrl)
                Log.d(TAG, "WebViewHost: reattaching retained WebView gameId=$gameId")
                onResourceDiagnostic(
                    DiagnosticSeverity.INFO,
                    "Reattached retained WebView for $gameId without loadUrl.",
                )
                retained
            } else {
                Log.d(TAG, "WebViewHost: creating WebView gameId=$gameId url=$launchUrl")
                onResourceDiagnostic(DiagnosticSeverity.INFO, "Creating WebView for $gameId.")
                WebView(MutableContextWrapper(ctx)).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.textZoom = textZoomPercent
                    if (isSharkUrl(launchUrl)) {
                        prepareSharkViewport(this)
                    } else if (launchUrl?.contains("trimps.github.io") == true) {
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                    } else if (isSbdUrl(launchUrl)) {
                        prepareSbdViewport(this)
                    }
                    val slot = Slot(
                        profileName = null,
                        appliedReloadEpoch = reloadEpoch,
                        appliedLoadToken = loadToken,
                        finishToken = loadToken,
                        textZoomPercent = textZoomPercent,
                        pageZoomPercent = pageZoomPercent,
                        mode = pageScaleMode,
                        presentationEpoch = presentationEpoch,
                        appliedTextZoom = textZoomPercent,
                        gameId = gameId,
                        navigationEpoch = navigationEpoch,
                        instanceId = NEXT_INSTANCE.getAndIncrement(),
                    )
                    slot.onTrace = onNavigationTrace
                    tag = slot
                    bindLayoutBridge(this, slot)
                    ensureLayoutListener(this)
                    bindSbdTouch(this, gameId, launchUrl)
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            val message = consoleMessage?.message() ?: return true
                            onConsoleMessage("${consoleMessage.messageLevel()}: $message")
                            return true
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            val spec = documentGate.current()
                            val mainFrame = request.isForMainFrame
                            val serve = StorageBootstrap.shouldServe(spec, request.url.toString(), mainFrame)
                            if (mainFrame) {
                                onNavigationTrace(
                                    "intercept main=true serve=$serve doc=${spec.document} nav=${spec.navigationId} " +
                                        "url=${request.url}",
                                )
                            }
                            if (!serve) return null
                            val html = StorageBootstrap.document(spec.phase, spec.storageKey, spec.payload)
                            return WebResourceResponse(
                                "text/html",
                                "utf-8",
                                200,
                                "OK",
                                mapOf("Cache-Control" to "no-store"),
                                html.byteInputStream(StandardCharsets.UTF_8),
                            )
                        }

                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            val current = view.tag as? Slot ?: return
                            val claim = acceptClaim(current, url, NavEvent.STARTED)
                            Log.d(TAG, "WebViewHost: onPageStarted url=$url claim=${claim?.navigationId} gameId=$gameId")
                            if (claim != null) {
                                view.evaluateJavascript(
                                    NavigationWatch.observerScript(claim.navigationId, claim.documentToken),
                                    null,
                                )
                            }
                            if (claim == null || StorageBootstrap.isBootstrapUrl(url)) return
                            if (isSharkUrl(url)) {
                                view.evaluateJavascript(sharkDocumentStartScript(), null)
                            } else if (isEtherealUrl(url)) {
                                view.evaluateJavascript(EtherealFarmAdapter.JS_BOOT_OBSERVER, null)
                            }
                        }

                        override fun onPageCommitVisible(view: WebView, url: String) {
                            val current = view.tag as? Slot ?: return
                            acceptClaim(current, url, NavEvent.COMMITTED)
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            val current = view.tag as? Slot
                            val claim = if (current == null) null else acceptClaim(current, url, NavEvent.FINISHED)
                            Log.d(TAG, "WebViewHost: onPageFinished url=$url claim=${claim?.navigationId} gameId=$gameId")
                            if (current != null && claim != null && !StorageBootstrap.isBootstrapUrl(url)) {
                                current.layoutAppliedForUrl = null
                                current.appliedPageZoom = -1
                                current.appliedMode = null
                                current.forceReconcile = true
                                reconcilePresentation(view, current)
                            }
                            if (claim != null && url != "about:blank") {
                                onPageFinished(url, claim.loadToken, claim.navigationEpoch, claim.navigationId)
                            }
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError,
                        ) {
                            reportResource(
                                request,
                                "onReceivedError: ${error.errorCode} ${error.description} on ${request.url} (gameId=$gameId)",
                                null,
                            )
                        }

                        override fun onReceivedHttpError(
                            view: WebView,
                            request: WebResourceRequest,
                            errorResponse: WebResourceResponse,
                        ) {
                            reportResource(
                                request,
                                "onReceivedHttpError: ${errorResponse.statusCode} on ${request.url} (gameId=$gameId)",
                                errorResponse.statusCode,
                            )
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            onRendererGone(
                                "onRenderProcessGone: didCrash=${detail.didCrash()} priority=${detail.rendererPriorityAtExit()} (gameId=$gameId url=$launchUrl)",
                            )
                            return true
                        }

                        private fun reportResource(request: WebResourceRequest, message: String, status: Int?) {
                            val severity = classifyResourceFailure(
                                request.url.toString(),
                                status,
                                isMainFrameRequest(request),
                            )
                            if (severity == DiagnosticSeverity.FATAL) {
                                onMainFrameError(message)
                            } else {
                                onResourceDiagnostic(severity, message)
                            }
                        }
                    }
                    val profileName = profile?.name
                    if (shouldNavigate(profileName, launchUrl)) {
                        WebViewCompat.setProfile(this, profileName!!)
                        slot.profileName = profileName
                        Log.d(TAG, "WebViewHost: bound profile '$profileName' before $launchUrl")
                        navigate(
                            this,
                            slot,
                            documentGate,
                            launchUrl!!,
                            loadToken,
                            navigationEpoch,
                            "initial",
                            onExplicitLoad,
                            onNavigationTrace,
                        )
                    }
                    onWebViewCreated(this)
                }
            }
        },
        update = { webView ->
            val slot = (webView.tag as? Slot) ?: Slot(
                profileName = null,
                appliedReloadEpoch = -1,
                appliedLoadToken = -1,
                finishToken = -1,
                textZoomPercent = textZoomPercent,
                pageZoomPercent = pageZoomPercent,
                mode = pageScaleMode,
                presentationEpoch = presentationEpoch,
            ).also { webView.tag = it }
            ensureLayoutListener(webView)
            slot.gameId = gameId
            bindLayoutBridge(webView, slot)
            if (isSbdUrl(launchUrl) || gameId == SiliconBerylliumDeusSave.GAME_ID) {
                prepareSbdViewport(webView)
            }
            bindSbdTouch(webView, gameId, launchUrl)
            slot.textZoomPercent = textZoomPercent
            slot.pageZoomPercent = pageZoomPercent
            slot.mode = pageScaleMode
            slot.onAck = onPresentation
            if (presentationEpoch != slot.presentationEpoch) {
                slot.presentationEpoch = presentationEpoch
                slot.forceReconcile = true
                slot.retries = 0
                slot.confirming = false
            }
            reconcilePresentation(webView, slot)
            val profileName = profile?.name
            if (slot.profileName == null && shouldNavigate(profileName, launchUrl)) {
                WebViewCompat.setProfile(webView, profileName!!)
                slot.profileName = profileName
                Log.d(TAG, "WebViewHost: bound profile '$profileName' before $launchUrl")
                navigate(
                    webView,
                    slot,
                    documentGate,
                    launchUrl!!,
                    loadToken,
                    navigationEpoch,
                    "initial",
                    onExplicitLoad,
                    onNavigationTrace,
                )
            }
            if (slot.profileName != null && launchUrl != null && loadToken != slot.appliedLoadToken) {
                navigate(
                    webView,
                    slot,
                    documentGate,
                    launchUrl,
                    loadToken,
                    navigationEpoch,
                    "load-token",
                    onExplicitLoad,
                    onNavigationTrace,
                )
            }
            if (slot.profileName != null &&
                launchUrl != null &&
                reloadEpoch != slot.appliedReloadEpoch &&
                state is SessionState.Playing
            ) {
                navigate(
                    webView,
                    slot,
                    documentGate,
                    launchUrl,
                    loadToken,
                    navigationEpoch,
                    "reload-epoch",
                    onExplicitLoad,
                    onNavigationTrace,
                )
                slot.appliedReloadEpoch = reloadEpoch
            }
        },
        onRelease = { webView ->
            Log.d(TAG, "WebViewHost: composition released WebView gameId=$gameId")
            onRelease(webView)
            runCatching { (webView.parent as? ViewGroup)?.removeView(webView) }
        },
    )
}

private fun navigate(
    webView: WebView,
    slot: Slot,
    documentGate: DocumentGate,
    fallbackUrl: String,
    loadToken: Int,
    navigationEpoch: Int,
    reason: String,
    onExplicitLoad: (String) -> Unit,
    onNavigationTrace: (String) -> Unit,
) {
    val spec = documentGate.current()
    val url = spec.targetUrl.ifBlank { fallbackUrl }
    if (reason != "reload-epoch" &&
        slot.appliedLoadToken == loadToken &&
        slot.navigatedUrl == url
    ) {
        return
    }
    val gameUrl = spec.gameUrl.ifBlank { fallbackUrl }
    if (isSbdUrl(gameUrl)) {
        prepareSbdViewport(webView)
    }
    if (isSharkUrl(gameUrl)) {
        prepareSharkViewport(webView)
        if (!slot.documentStartInstalled) {
            slot.documentStartInstalled = installSharkDocumentStart(webView, gameUrl)
        }
    } else if (isEtherealUrl(gameUrl)) {
        slot.etherealScript?.let { handler -> runCatching { handler.remove() } }
        slot.etherealScript = installEtherealDocumentStart(webView, gameUrl)
    }
    slot.layoutAppliedForUrl = null
    slot.appliedPageZoom = -1
    val documentToken = "${spec.navigationId}t${System.nanoTime()}"
    installNavigationObserver(webView, slot, url, spec.navigationId, documentToken)
    val claim = NavClaim(
        navigationId = spec.navigationId,
        loadToken = loadToken,
        navigationEpoch = navigationEpoch,
        webViewGeneration = spec.webViewGeneration,
        url = url,
        document = spec.document.name,
        documentToken = documentToken,
    )
    synchronized(slot.claims) { slot.claims.addLast(claim) }
    slot.appliedLoadToken = loadToken
    slot.finishToken = loadToken
    slot.navigationEpoch = navigationEpoch
    slot.navigatedUrl = url
    slot.onTrace = onNavigationTrace
    val outcome = try {
        webView.loadUrl(url)
        "returned"
    } catch (error: Throwable) {
        "threw:${error.javaClass.simpleName}"
    }
    val message =
        "loadUrl $outcome reason=$reason nav=${claim.navigationId} token=$loadToken " +
            "epoch=$navigationEpoch doc=${claim.document} docToken=${claim.documentToken} " +
            "instance=${slot.instanceId} attached=${webView.isAttachedToWindow} " +
            "size=${webView.width}x${webView.height} url=$url"
    Log.d(TAG, "WebViewHost: $message")
    onExplicitLoad(reason)
    onNavigationTrace(message)
}

private fun acceptClaim(slot: Slot, url: String, event: NavEvent): NavClaim? {
    val decision = synchronized(slot.claims) {
        val claims = slot.claims.toList()
        val decision = attributeNavigation(claims, url, event)
        val accepted = decision.claim
        if (accepted != null) {
            val index = slot.claims.indexOfLast { it.navigationId == accepted.navigationId && it.url == accepted.url }
            if (index >= 0) slot.claims[index] = accepted
        }
        decision
    }
    val claim = decision.claim
    if (claim == null) {
        val reason = decision.staleReason ?: "unmatched"
        slot.onTrace?.invoke(
            "stale ${event.name.lowercase()} url=$url reason=$reason instance=${slot.instanceId}",
        )
        return null
    }
    slot.onTrace?.invoke(
        "${event.name.lowercase()} nav=${claim.navigationId} token=${claim.loadToken} " +
            "epoch=${claim.navigationEpoch} doc=${claim.document} instance=${slot.instanceId} url=$url",
    )
    return claim
}

private fun ensureLayoutListener(webView: WebView) {
    val slot = webView.tag as? Slot ?: return
    if (slot.listener != null) return
    val listener = View.OnLayoutChangeListener { view, left, top, right, bottom, _, _, _, _ ->
        val current = view.tag as? Slot ?: return@OnLayoutChangeListener
        val width = right - left
        val height = bottom - top
        if (width == current.viewWidth && height == current.viewHeight) return@OnLayoutChangeListener
        val jumped = current.viewWidth < 0 ||
            abs(width - current.viewWidth) > 24 ||
            abs(height - current.viewHeight) > 24
        current.viewWidth = width
        current.viewHeight = height
        current.forceReconcile = true
        current.confirming = false
        if (jumped) {
            current.retries = 0
            current.viewportPolls = 0
            current.viewportStable = 0
            current.holdZoom = isSharkUrl((view as? WebView)?.url)
            current.unlockPosted = false
            current.gaveUpWidth = -1
            current.gaveUpHeight = -1
            val live = view as? WebView
            if (live != null && isSbdUrl(live.url)) {
                live.evaluateJavascript(SiliconBerylliumDeusLayout.cancelGestureScript(), null)
            }
        }
        Log.d(TAG, "WebViewHost: size ${width}x$height; reconciling presentation without reload")
        current.onTrace?.invoke(
            "layout ${width}x$height attached=${view.isAttachedToWindow} instance=${current.instanceId}",
        )
        view.post { reconcilePresentation(view as WebView, current) }
    }
    slot.listener = listener
    webView.addOnLayoutChangeListener(listener)
}

internal fun isSharkUrl(url: String?): Boolean = url?.contains("shark-incremental") == true

internal fun isEtherealUrl(url: String?): Boolean = url?.contains("etherealfarm") == true

internal fun isSbdUrl(url: String?): Boolean = url?.contains("siliconBerylliumDeus") == true

internal fun bindSbdTouch(webView: WebView, gameId: String, launchUrl: String?) {
    if (gameId != SiliconBerylliumDeusSave.GAME_ID &&
        !isSbdUrl(launchUrl) &&
        !isSbdUrl(webView.url)
    ) {
        return
    }
    webView.setOnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                view.parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                view.parent?.requestDisallowInterceptTouchEvent(false)
        }
        false
    }
}

private fun installNavigationObserver(
    webView: WebView,
    slot: Slot,
    url: String,
    navigationId: Long,
    token: String,
) {
    slot.navigationScript?.let { handler ->
        runCatching { handler.remove() }
    }
    slot.navigationScript = null
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
    val rules = originRules(url)
    if (rules.isEmpty()) return
    slot.navigationScript = runCatching {
        WebViewCompat.addDocumentStartJavaScript(
            webView,
            NavigationWatch.observerScript(navigationId, token),
            rules,
        )
    }.getOrNull()
}

private fun originRules(url: String?): Set<String> {
    if (url.isNullOrBlank()) return emptySet()
    val match = Regex("^(https?)://([^/]+)").find(url) ?: return emptySet()
    return setOf("${match.groupValues[1]}://${match.groupValues[2]}")
}

internal fun installEtherealDocumentStart(
    webView: WebView,
    url: String?,
): ScriptHandler? {
    if (!isEtherealUrl(url) || url.isNullOrBlank()) return null
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return null
    val match = Regex("^(https?)://([^/]+)").find(url) ?: return null
    val rules = setOf("${match.groupValues[1]}://${match.groupValues[2]}")
    return runCatching {
        WebViewCompat.addDocumentStartJavaScript(webView, EtherealFarmAdapter.JS_BOOT_OBSERVER, rules)
    }.getOrNull()
}

/** Wide viewport stays on so a device-width meta can track both fold postures. */
internal fun prepareSharkViewport(webView: WebView) {
    webView.settings.useWideViewPort = true
    webView.settings.loadWithOverviewMode = false
}

internal fun prepareSbdViewport(webView: WebView) {
    webView.settings.useWideViewPort = true
    webView.settings.loadWithOverviewMode = true
}

/** Origin rules for [sharkDocumentStartScript]. Empty when [url] is not Shark. */
internal fun sharkDocumentStartRules(url: String?): Set<String> {
    if (!isSharkUrl(url) || url.isNullOrBlank()) return emptySet()
    val match = Regex("^(https?)://([^/]+)").find(url) ?: return emptySet()
    return setOf("${match.groupValues[1]}://${match.groupValues[2]}")
}

/**
 * Registers the device-width meta before the Shark document is parsed.
 * Returns false when the WebView cannot install a document-start script.
 * [onPageStarted] still writes the same meta in that case.
 */
internal fun installSharkDocumentStart(webView: WebView, url: String?): Boolean {
    val rules = sharkDocumentStartRules(url)
    if (rules.isEmpty()) return false
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return false
    return runCatching {
        WebViewCompat.addDocumentStartJavaScript(webView, sharkDocumentStartScript(), rules)
        true
    }.getOrDefault(false)
}

/**
 * A stale Shark viewport gets another in-place unlock when the view size
 * has changed and this size has not already exhausted its polls.
 */
internal fun shouldRearmSharkViewport(
    shark: Boolean,
    fault: String,
    viewWidth: Int,
    viewHeight: Int,
    unlockedWidth: Int,
    unlockedHeight: Int,
    gaveUpWidth: Int,
    gaveUpHeight: Int,
): Boolean {
    if (!shark || viewWidth <= 0 || viewHeight <= 0) return false
    if (fault != FAULT_STALE_VIEWPORT && fault != FAULT_STALE_FRAME) return false
    if (viewWidth == unlockedWidth && viewHeight == unlockedHeight) return false
    if (viewWidth == gaveUpWidth && viewHeight == gaveUpHeight) return false
    return true
}

/** Shark, Trimps, and FE000000 share the viewport fitter. Synergism does not. */
internal fun wantsDocumentLayout(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    return isSharkUrl(url) ||
        url.contains("trimps.github.io") ||
        url.contains("fe000000")
}

/** The next Shark reconcile must rebuild the layout viewport before it applies zoom. */
internal fun armSharkViewportUnlock(webView: WebView) {
    val slot = webView.tag as? Slot ?: return
    if (!isSharkUrl(webView.url)) return
    slot.holdZoom = true
    slot.unlockPosted = false
    slot.viewportPolls = 0
    slot.viewportStable = 0
    slot.retries = 0
    slot.forceReconcile = true
    slot.confirming = false
}

/**
 * Asks Chromium to read the current view size again. Does not navigate or
 * recreate the WebView. Shark keeps wide-viewport mode so a later fold can
 * resolve device-width. Other games restore the previous viewport settings.
 */
internal fun nudgeStaleViewport(webView: WebView) {
    if (!webView.isAttachedToWindow) return
    if (isSharkUrl(webView.url)) {
        unlockSharkViewport(webView)
        return
    }
    val settings = webView.settings
    val wide = settings.useWideViewPort
    val overview = settings.loadWithOverviewMode
    runCatching { webView.dispatchConfigurationChanged(webView.resources.configuration) }
    settings.useWideViewPort = !wide
    webView.post {
        settings.useWideViewPort = wide
        settings.loadWithOverviewMode = overview
        webView.requestLayout()
        val scale = webView.scale
        val density = webView.resources.displayMetrics.density
        if (scale > 0.05f && abs(scale - 1f) > 0.08f && abs(scale - density) > 0.2f) {
            runCatching { webView.zoomBy(1f / scale) }
        }
        runCatching {
            webView.evaluateJavascript(
                "window.dispatchEvent(new Event('resize'));" +
                    "if(window.visualViewport)window.visualViewport.dispatchEvent(new Event('resize'));",
                null,
            )
        }
    }
}

/**
 * Clears a cover-sized layout that WebView is stretching across the inner screen.
 * Page zoom stays off until the layout viewport matches the view.
 */
@Suppress("DEPRECATION")
internal fun unlockSharkViewport(webView: WebView) {
    if (!webView.isAttachedToWindow) return
    val settings = webView.settings
    settings.useWideViewPort = true
    settings.loadWithOverviewMode = false
    runCatching { webView.dispatchConfigurationChanged(webView.resources.configuration) }
    runCatching { webView.evaluateJavascript(viewportUnlockScript(), null) }
    webView.post {
        runCatching { webView.setInitialScale(0) }
        webView.requestLayout()
    }
}

private fun reconcilePresentation(webView: WebView, slot: Slot) {
    if (!webView.isAttachedToWindow) return
    val textChanged = slot.appliedTextZoom != slot.textZoomPercent
    if (textChanged) {
        webView.settings.textZoom = slot.textZoomPercent
        slot.appliedTextZoom = slot.textZoomPercent
    }
    val url = webView.url
    if (url.isNullOrBlank() || url == "about:blank") {
        if (textChanged) publishTextOnly(slot)
        return
    }
    val shark = isSharkUrl(url)
    if (!shark) slot.holdZoom = false
    if (shark && slot.holdZoom && !slot.unlockPosted) {
        slot.unlockPosted = true
        slot.viewportStable = 0
        Log.i(TAG, "reconcile unlock shark view=${webView.width}x${webView.height}")
        unlockSharkViewport(webView)
        webView.postDelayed({
            if (!webView.isAttachedToWindow) return@postDelayed
            slot.forceReconcile = true
            reconcilePresentation(webView, slot)
        }, UNLOCK_DELAY_MS)
        return
    }
    val densityNow = webView.resources.displayMetrics.density
    val settled = !slot.forceReconcile &&
        slot.appliedPageZoom == slot.pageZoomPercent &&
        slot.appliedMode == slot.mode &&
        slot.lastAck?.ok == true &&
        presentationSettled(slot.lastFault) &&
        slot.viewWidth == slot.ackedWidth &&
        slot.viewHeight == slot.ackedHeight &&
        abs(densityNow - slot.ackedDensity) <= 0.02f
    if (settled) {
        if (textChanged) publishTextOnly(slot)
        return
    }
    val flush = slot.forceReconcile
    slot.forceReconcile = false
    val generation = ++slot.generation
    val mode = slot.mode
    val percent = slot.pageZoomPercent
    val textZoom = slot.textZoomPercent
    val sampledWidth = webView.width
    val sampledHeight = webView.height
    if (sampledWidth > 0) slot.viewWidth = sampledWidth
    if (sampledHeight > 0) slot.viewHeight = sampledHeight
    val density = webView.resources.displayMetrics.density
    val parentWidth = (webView.parent as? View)?.width ?: 0
    val expectW = cssPixelSize(sampledWidth, density)
    val expectH = cssPixelSize(sampledHeight, density)
    if (flush || slot.layoutAppliedForUrl != url) {
        if (isSharkUrl(url)) webView.evaluateJavascript(SharkLayout.injectionScript(), null)
        if (url.contains("trimps.github.io")) webView.evaluateJavascript(TrimpsLayout.injectionScript(), null)
        if (isSbdUrl(url)) {
            val layoutUrl = url
            webView.evaluateJavascript(SiliconBerylliumDeusLayout.injectionScript()) { raw ->
                val current = runCatching { webView.url }.getOrNull()
                if (unwrapJsResult(raw) == SiliconBerylliumDeusLayout.MARKER && current == layoutUrl) {
                    slot.layoutAppliedForUrl = layoutUrl
                }
            }
        }
        if (wantsDocumentLayout(url)) {
            val layoutUrl = url
            val metrics = if (isSharkUrl(url)) SharkLayout.STABLE_METRICS else ""
            val line = if (isSharkUrl(url)) SharkLayout.STABLE_LINE else ""
            val saved = LayoutReservationStore(webView.context).read(slot.gameId)
            webView.evaluateJavascript(
                DocumentLayout.injectionScript(
                    expectW,
                    metrics,
                    line,
                    saved,
                    slot.textZoomPercent,
                    zoomLiteral(slot.pageZoomPercent),
                ),
            ) { raw ->
                val current = runCatching { webView.url }.getOrNull()
                if (unwrapJsResult(raw) == DocumentLayout.MARKER && current == layoutUrl) {
                    slot.layoutAppliedForUrl = layoutUrl
                }
            }
        }
    }
    Log.i(
        TAG,
        "reconcile before view=${sampledWidth}x$sampledHeight parent=$parentWidth " +
            "expect=${expectW}x$expectH density=$density mode=${mode.stored()} " +
            "page=$percent text=$textZoom flush=$flush hold=${slot.holdZoom}",
    )
    val script = presentationScript(mode, percent, flush, expectW, expectH, applyZoom = !slot.holdZoom)
    val started = runCatching {
        webView.evaluateJavascript(script) { raw ->
            if (generation != slot.generation) return@evaluateJavascript
            val widthNow = webView.width
            val heightNow = webView.height
            val parsed = parsePresentationAck(raw, percent, textZoom)
            if (parsed == null) {
                Log.i(TAG, "reconcile fault=$FAULT_TIMEOUT view=${widthNow}x$heightNow raw=${raw?.take(240)}")
                retryReconcile(webView, slot, generation, FAULT_TIMEOUT)
                return@evaluateJavascript
            }
            if (widthNow != sampledWidth || heightNow != sampledHeight) {
                Log.i(
                    TAG,
                    "reconcile fault=$FAULT_NATIVE view moved $sampledWidth x $sampledHeight -> $widthNow x $heightNow",
                )
                slot.forceReconcile = true
                retryReconcile(webView, slot, generation, FAULT_NATIVE)
                return@evaluateJavascript
            }
            val densityNow = webView.resources.displayMetrics.density
            val parentNow = (webView.parent as? View)?.width ?: parentWidth
            val fault = assessPresentation(
                parsed,
                widthNow,
                heightNow,
                densityNow,
                webView.scale,
                parentNow,
            )
            val accepted = presentationSettled(fault)
            val ack = parsed.copy(ok = accepted, fault = fault)
            Log.i(
                TAG,
                "reconcile fault=$fault accepted=$accepted view=${widthNow}x$heightNow " +
                    "inner=${ack.innerWidth}x${ack.innerHeight} vv=${ack.visualWidth}x${ack.visualHeight} " +
                    "vs=${ack.viewportScale} pageScale=${webView.scale} zoom=${ack.rootZoom}/${ack.bodyZoom} " +
                    "scroll=${ack.scrollWidth} client=${ack.clientWidth}",
            )
            slot.lastAck = ack
            slot.lastFault = fault
            if (slot.holdZoom && shark) {
                val ready = viewportReadyForZoom(fault)
                if (ready) slot.viewportStable += 1 else slot.viewportStable = 0
                slot.viewportPolls += 1
                Log.i(
                    TAG,
                    "reconcile viewport stable=${slot.viewportStable} poll=${slot.viewportPolls} fault=$fault " +
                        "inner=${ack.innerWidth}x${ack.innerHeight}",
                )
                if (slot.viewportStable >= 2) {
                    slot.holdZoom = false
                    slot.unlockPosted = false
                    slot.viewportPolls = 0
                    slot.unlockedWidth = widthNow
                    slot.unlockedHeight = heightNow
                    slot.gaveUpWidth = -1
                    slot.gaveUpHeight = -1
                    slot.forceReconcile = true
                    webView.post { reconcilePresentation(webView, slot) }
                    return@evaluateJavascript
                }
                if (slot.viewportPolls >= MAX_VIEWPORT_POLLS) {
                    slot.holdZoom = false
                    slot.unlockPosted = false
                    slot.gaveUpWidth = widthNow
                    slot.gaveUpHeight = heightNow
                    retryReconcile(webView, slot, generation, fault)
                    return@evaluateJavascript
                }
                if (!ready && slot.viewportPolls == 4) unlockSharkViewport(webView)
                webView.postDelayed({
                    if (generation != slot.generation || !webView.isAttachedToWindow) return@postDelayed
                    slot.forceReconcile = true
                    reconcilePresentation(webView, slot)
                }, UNLOCK_DELAY_MS)
                return@evaluateJavascript
            }
            slot.onAck?.invoke(ack)
            if (accepted) {
                slot.appliedPageZoom = percent
                slot.appliedMode = mode
                slot.ackedWidth = widthNow
                slot.ackedHeight = heightNow
                slot.ackedDensity = densityNow
                slot.retries = 0
                slot.gaveUpWidth = -1
                slot.gaveUpHeight = -1
                if (!slot.confirming) scheduleConfirmation(webView, slot, generation)
                slot.confirming = false
            } else {
                if (shouldRearmSharkViewport(
                        shark = shark,
                        fault = fault,
                        viewWidth = widthNow,
                        viewHeight = heightNow,
                        unlockedWidth = slot.unlockedWidth,
                        unlockedHeight = slot.unlockedHeight,
                        gaveUpWidth = slot.gaveUpWidth,
                        gaveUpHeight = slot.gaveUpHeight,
                    )
                ) {
                    if (slot.viewportPolls >= MAX_VIEWPORT_POLLS) {
                        slot.viewportPolls = 0
                        slot.retries = 0
                    }
                    slot.holdZoom = true
                    slot.unlockPosted = false
                    slot.viewportStable = 0
                    slot.forceReconcile = true
                    webView.post { reconcilePresentation(webView, slot) }
                    return@evaluateJavascript
                }
                if (!shark && (fault == FAULT_STALE_VIEWPORT || fault == FAULT_STALE_FRAME)) {
                    nudgeStaleViewport(webView)
                } else {
                    webView.requestLayout()
                }
                retryReconcile(webView, slot, generation, fault)
            }
        }
    }
    if (started.isFailure) {
        Log.i(TAG, "reconcile skipped ${started.exceptionOrNull()?.javaClass?.simpleName}")
    }
}

private fun scheduleConfirmation(webView: WebView, slot: Slot, generation: Int) {
    webView.postDelayed({
        if (!webView.isAttachedToWindow || generation != slot.generation) return@postDelayed
        val width = webView.width
        val height = webView.height
        val density = webView.resources.displayMetrics.density
        val drifted = width != slot.ackedWidth ||
            height != slot.ackedHeight ||
            abs(density - slot.ackedDensity) > 0.02f
        slot.confirming = true
        slot.forceReconcile = true
        if (drifted) {
            Log.i(TAG, "reconcile confirm drifted view=${width}x$height density=$density")
            slot.confirming = false
        }
        reconcilePresentation(webView, slot)
    }, CONFIRM_DELAY_MS)
}

private fun publishTextOnly(slot: Slot) {
    val previous = slot.lastAck ?: return
    val next = previous.copy(textZoom = slot.textZoomPercent)
    slot.lastAck = next
    slot.onAck?.invoke(next)
}

private fun retryReconcile(webView: WebView, slot: Slot, generation: Int, fault: String) {
    if (slot.retries >= MAX_PRESENTATION_RETRIES) {
        slot.gaveUpWidth = webView.width
        slot.gaveUpHeight = webView.height
        Log.i(
            TAG,
            "reconcile fault=$FAULT_TIMEOUT last=$fault view=${webView.width}x${webView.height} " +
                "inner=${slot.lastAck?.innerWidth}x${slot.lastAck?.innerHeight} " +
                "vs=${slot.lastAck?.viewportScale}",
        )
        val timedOut = slot.lastAck?.copy(ok = false, fault = FAULT_TIMEOUT)
        if (timedOut != null) {
            slot.lastAck = timedOut
            slot.lastFault = FAULT_TIMEOUT
            slot.onAck?.invoke(timedOut)
        }
        return
    }
    slot.retries += 1
    val delay = 40L * slot.retries + 20L * slot.retries * slot.retries
    webView.postDelayed({
        if (generation != slot.generation) return@postDelayed
        if (!webView.isAttachedToWindow) return@postDelayed
        slot.forceReconcile = true
        reconcilePresentation(webView, slot)
    }, delay)
}

private class Slot(
    var profileName: String?,
    var appliedReloadEpoch: Int,
    var appliedLoadToken: Int,
    var finishToken: Int,
    var textZoomPercent: Int,
    var pageZoomPercent: Int,
    var mode: PageScaleMode,
    var presentationEpoch: Int,
    var appliedTextZoom: Int = -1,
    var appliedPageZoom: Int = -1,
    var appliedMode: PageScaleMode? = null,
    var layoutAppliedForUrl: String? = null,
    var viewWidth: Int = -1,
    var viewHeight: Int = -1,
    var ackedWidth: Int = -1,
    var ackedHeight: Int = -1,
    var ackedDensity: Float = 0f,
    var forceReconcile: Boolean = true,
    var confirming: Boolean = false,
    var generation: Int = 0,
    var retries: Int = 0,
    var holdZoom: Boolean = false,
    var unlockPosted: Boolean = false,
    var viewportStable: Int = 0,
    var viewportPolls: Int = 0,
    var unlockedWidth: Int = -1,
    var unlockedHeight: Int = -1,
    var gaveUpWidth: Int = -1,
    var gaveUpHeight: Int = -1,
    var documentStartInstalled: Boolean = false,
    var navigationEpoch: Int = 0,
    var navigatedUrl: String? = null,
    var lastFault: String = "",
    var lastAck: PresentationAck? = null,
    var onAck: ((PresentationAck) -> Unit)? = null,
    var listener: View.OnLayoutChangeListener? = null,
    var gameId: String = "",
    var layoutBridge: LayoutReservationBridge? = null,
    var instanceId: Int = 0,
    var onTrace: ((String) -> Unit)? = null,
    var navigationScript: ScriptHandler? = null,
    var etherealScript: ScriptHandler? = null,
    val claims: ArrayDeque<NavClaim> = ArrayDeque(),
)

private fun bindLayoutBridge(webView: WebView, slot: Slot) {
    val existing = slot.layoutBridge
    if (existing != null) {
        existing.gameId = slot.gameId
        return
    }
    val bridge = LayoutReservationBridge(LayoutReservationStore(webView.context))
    bridge.gameId = slot.gameId
    slot.layoutBridge = bridge
    webView.addJavascriptInterface(bridge, "hubLayout")
}

private val NEXT_INSTANCE = AtomicInteger(1)

private const val MAX_PRESENTATION_RETRIES = 6
private const val MAX_VIEWPORT_POLLS = 10
private const val CONFIRM_DELAY_MS = 200L
private const val UNLOCK_DELAY_MS = 80L
