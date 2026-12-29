package com.localagent.app.core.tools

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.localagent.app.core.model.PermissionPolicy
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/**
 * Persistent host-owned Chromium [WebView] backed by a [MutableContextWrapper]:
 * - Starts with [Context.getApplicationContext] so agent browser automation and JS-heavy
 *   web research work reliably in the background even while the Browser bottom sheet is closed.
 * - Swaps its base context to the active `Activity` context only while attached inside
 *   `BrowserScreen`'s host [FrameLayout], and immediately reverts to [applicationContext] on
 *   detach so `Activity` instances are never leaked.
 * - Enforces [GuardrailsEngine.checkEgressAllowed] on every navigation and redirect hop at the
 *   WebView host layer (`shouldOverrideUrlLoading` + `shouldInterceptRequest`).
 * - Applies an offscreen virtual viewport (`1080x1920`) whenever detached so DOM layout queries,
 *   clicks, scrolling, and `draw(canvas)` screenshots remain functional in the background.
 */
class PersistentWebViewHost(
    appContext: Context,
    private val controller: BrowserController,
    private val policyProvider: () -> PermissionPolicy
) : BrowserBridgeDelegate {

    companion object {
        const val OFFSCREEN_WIDTH_PX = 1080
        const val OFFSCREEN_HEIGHT_PX = 1920
        const val MOBILE_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    private val applicationContext: Context = appContext.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val contextWrapper = MutableContextWrapper(applicationContext)

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var isAttachedToUi: Boolean = false

    @Volatile
    private var desktopMode: Boolean = false

    @Volatile
    private var isDestroyed: Boolean = false

    @Volatile
    private var isInternalBlankReset: Boolean = false

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebViewOnMain(): WebView? {
        if (isDestroyed) return null
        webView?.let { return it }

        val created = runCatching {
            WebView(contextWrapper).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                @Suppress("DEPRECATION")
                settings.databaseEnabled = true
                settings.loadsImagesAutomatically = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                applyDesktopModeSettings(this, desktopMode)

                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                    cm.flush()
                }

                webChromeClient = object : WebChromeClient() {
                    override fun onReceivedTitle(view: WebView?, title: String?) {
                        if (!title.isNullOrBlank()) {
                            controller.onTitleChanged(title)
                        }
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val targetUrl = request?.url?.toString().orEmpty()
                        if (isInternalBlankReset && targetUrl == "about:blank") return false
                        val blocked = controller.shouldBlockNavigation(targetUrl, policyProvider())
                        return blocked != null
                    }

                    @Suppress("OVERRIDE_DEPRECATION")
                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                        val targetUrl = url.orEmpty()
                        if (isInternalBlankReset && targetUrl == "about:blank") return false
                        val blocked = controller.shouldBlockNavigation(targetUrl, policyProvider())
                        return blocked != null
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val targetUrl = request?.url?.toString().orEmpty()
                        if (targetUrl.isBlank()) return null
                        if (isInternalBlankReset && targetUrl == "about:blank") return null

                        val policy = policyProvider()
                        if (request?.isForMainFrame == true) {
                            val blocked = controller.shouldBlockNavigation(targetUrl, policy)
                            if (blocked != null) {
                                return blockedWebResourceResponse(blocked)
                            }
                        } else {
                            val blockedSub = controller.shouldBlockSubresource(targetUrl, policy)
                            if (blockedSub != null) {
                                return blockedWebResourceResponse(blockedSub)
                            }
                        }
                        return null
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        if (!url.isNullOrBlank() && url != "about:blank") {
                            controller.onPageStarted(url)
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (isInternalBlankReset && url == "about:blank") return
                        runCatching { CookieManager.getInstance().flush() }
                        controller.onPageFinished(url.orEmpty(), view?.title.orEmpty())
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame == true) {
                            val desc = error?.description?.toString().orEmpty().ifBlank { "Page load error" }
                            controller.onPageLoadError(request.url?.toString().orEmpty(), desc)
                        }
                    }
                }

                ensureOffscreenLayout(this)
            }
        }.getOrNull()

        if (created != null) {
            webView = created
        }
        return created
    }

    private fun blockedWebResourceResponse(reason: String): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            403,
            "Blocked by Guardrails",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream("Blocked by Guardrails: $reason".toByteArray(Charsets.UTF_8))
        )

    private fun applyDesktopModeSettings(wv: WebView, enabled: Boolean) {
        val settings = wv.settings
        if (enabled) {
            settings.userAgentString = DESKTOP_CHROME_UA
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
        } else {
            settings.userAgentString = MOBILE_CHROME_UA
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = false
        }
    }

    private fun ensureOffscreenLayout(wv: WebView) {
        if (!isAttachedToUi || wv.width <= 0 || wv.height <= 0) {
            val wSpec = View.MeasureSpec.makeMeasureSpec(OFFSCREEN_WIDTH_PX, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(OFFSCREEN_HEIGHT_PX, View.MeasureSpec.EXACTLY)
            wv.measure(wSpec, hSpec)
            wv.layout(0, 0, OFFSCREEN_WIDTH_PX, OFFSCREEN_HEIGHT_PX)
        }
    }

    /**
     * Attaches the persistent [WebView] into a live Compose host [FrameLayout], swapping the
     * [MutableContextWrapper] base context to [activityContext] for interactive UI support.
     */
    fun attachToContainer(container: FrameLayout, activityContext: Context) {
        runOnMain {
            val wv = ensureWebViewOnMain() ?: return@runOnMain
            contextWrapper.baseContext = activityContext
            val existingParent = wv.parent as? ViewGroup
            if (existingParent != null && existingParent !== container) {
                existingParent.removeView(wv)
            }
            if (wv.parent !== container) {
                container.removeAllViews()
                container.addView(
                    wv,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
            isAttachedToUi = true
            wv.onResume()
            applyDesktopModeSettings(wv, desktopMode)

            val currentLoaded = wv.url.orEmpty()
            if (currentLoaded.isBlank() || currentLoaded == "about:blank") {
                val initialUrl = controller.uiState.value.currentUrl
                if (initialUrl.isNotBlank() &&
                    controller.checkEgressAllowed(initialUrl, policyProvider()).isSuccess
                ) {
                    wv.loadUrl(initialUrl)
                }
            }
        }
    }

    /**
     * Detaches the persistent [WebView] from [container] WITHOUT destroying it, reverting the
     * context wrapper back to [applicationContext] and restoring offscreen `1080x1920` layout.
     */
    fun detachFromContainer(container: FrameLayout) {
        runOnMain {
            val wv = webView ?: return@runOnMain
            if (wv.parent === container) {
                container.removeView(wv)
                contextWrapper.baseContext = applicationContext
                isAttachedToUi = false
                ensureOffscreenLayout(wv)
                flushCookies()
            }
        }
    }

    fun flushCookies() {
        runCatching { CookieManager.getInstance().flush() }
    }

    override fun setDesktopMode(enabled: Boolean, reloadIfChanged: Boolean) {
        val changed = desktopMode != enabled
        desktopMode = enabled
        if (webView != null) {
            runOnMain {
                webView?.let { wv ->
                    applyDesktopModeSettings(wv, enabled)
                    if (changed && reloadIfChanged && !wv.url.isNullOrBlank() && wv.url != "about:blank") {
                        wv.reload()
                    }
                }
            }
        }
    }

    override fun loadUrl(url: String) {
        runOnMain {
            val wv = ensureWebViewOnMain() ?: return@runOnMain
            if (!isAttachedToUi) ensureOffscreenLayout(wv)
            wv.loadUrl(url)
        }
    }

    override suspend fun evaluateJs(script: String): String = suspendCancellableCoroutine { cont ->
        runOnMain {
            val wv = ensureWebViewOnMain()
            if (wv == null) {
                if (cont.isActive) cont.resume("")
                return@runOnMain
            }
            if (!isAttachedToUi) ensureOffscreenLayout(wv)
            wv.evaluateJavascript(script) { value ->
                if (cont.isActive) cont.resume(value.orEmpty())
            }
        }
    }

    override fun goBack() {
        runOnMain {
            webView?.let { wv -> if (wv.canGoBack()) wv.goBack() }
        }
    }

    override fun reload() {
        runOnMain {
            webView?.reload()
        }
    }

    override suspend fun captureScreenshot(): ByteArray? = suspendCancellableCoroutine { cont ->
        runOnMain {
            val bytes = runCatching {
                val wv = ensureWebViewOnMain() ?: return@runCatching null
                if (!isAttachedToUi || wv.width <= 0 || wv.height <= 0) {
                    ensureOffscreenLayout(wv)
                }
                val w = wv.width.coerceAtLeast(1)
                val h = wv.height.coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                wv.draw(canvas)
                try {
                    ImageAttachmentHelper.compressBitmapToJpegBytes(bmp)
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }.getOrNull()
            if (cont.isActive) cont.resume(bytes)
        }
    }

    /**
     * Permanently tears down the persistent [WebView] on application/container shutdown.
     */
    fun destroy() {
        isDestroyed = true
        if (controller.delegate === this) {
            controller.delegate = null
        }
        runOnMain {
            val wv = webView ?: return@runOnMain
            webView = null
            isAttachedToUi = false
            (wv.parent as? ViewGroup)?.removeView(wv)
            contextWrapper.baseContext = applicationContext
            flushCookies()
            isInternalBlankReset = true
            runCatching {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.clearHistory()
                wv.removeAllViews()
                wv.destroy()
            }
            isInternalBlankReset = false
        }
    }
}
