package com.msb.browser.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.msb.browser.model.FingerprintProfile
import com.msb.browser.model.MacroStep
import com.msb.browser.model.TabSession

class WebViewSessionManager(
    private val context: Context,
    private val maxCachedWebViews: Int = 4,
    private val onPageUpdated: (tabId: String, url: String, title: String) -> Unit,
    private val onRecordedStep: (MacroStep) -> Unit
) {
    private val activeViews = LinkedHashMap<String, WebView>(maxCachedWebViews, 0.75f, true)
    private var isRecording = false
    private var lastRecordTs = 0L

    fun setRecording(recording: Boolean) {
        isRecording = recording
        if (recording) {
            lastRecordTs = 0L
            activeViews.values.forEach { wv ->
                wv.evaluateJavascript(MacroScripts.buildRecorderScript(), null)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateWebView(
        tab: TabSession,
        profile: FingerprintProfile?,
        onAttachToContainer: (WebView) -> Unit
    ): WebView {
        // Pause all other background WebViews to stop background JS/timers/animations
        activeViews.forEach { (id, view) ->
            if (id != tab.tabId) {
                try { view.onPause() } catch (_: Exception) {}
            }
        }

        val existing = activeViews[tab.tabId]
        if (existing != null) {
            try { existing.onResume() } catch (_: Exception) {}
            onAttachToContainer(existing)
            return existing
        }

        // Evict least-recently-used WebView if pool exceeds maxCachedWebViews
        while (activeViews.size >= maxCachedWebViews) {
            val eldestKey = activeViews.keys.firstOrNull() ?: break
            val eldest = activeViews.remove(eldestKey)
            eldest?.let { destroyWebViewCleanly(it) }
        }

        val wv = WebView(context)
        wv.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        // Isolate cookies & storage per session using AndroidX WebView Multi-Profile API
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            val profileName = if (tab.incognito) {
                "incognito_${tab.tabId}_${System.currentTimeMillis()}"
            } else {
                "session_${tab.sessionNum}"
            }
            ProfileStore.getInstance().getOrCreateProfile(profileName)
            WebViewCompat.setProfile(wv, profileName)
        }

        val settings = wv.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.layoutAlgorithm = WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        wv.setInitialScale(0)
        wv.isHorizontalScrollBarEnabled = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        if (profile != null && profile.userAgent.isNotBlank()) {
            settings.userAgentString = profile.userAgent
        }

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

        val fpScript = FingerprintInjector.buildScript(profile)
        if (fpScript.isNotBlank() && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, fpScript, setOf("*"))
        }

        wv.addJavascriptInterface(object {
            @JavascriptInterface
            fun onRecordedStep(type: String, selector: String, value: String, x: Float, y: Float) {
                if (!isRecording) return
                val now = System.currentTimeMillis()
                val delay = if (lastRecordTs == 0L) {
                    350L
                } else {
                    (now - lastRecordTs).coerceIn(200L, 3000L)
                }
                lastRecordTs = now
                onRecordedStep(
                    MacroStep(
                        type = type,
                        selector = selector,
                        value = value,
                        x = x,
                        y = y,
                        delayMs = delay
                    )
                )
            }
        }, "MSBBridge")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (fpScript.isNotBlank()) {
                    view?.evaluateJavascript(fpScript, null)
                }
                if (!url.isNullOrBlank()) {
                    onPageUpdated(tab.tabId, url, view?.title ?: tab.title)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                view?.evaluateJavascript(MacroScripts.buildAndroidViewportFixScript(), null)
                if (isRecording) {
                    view?.evaluateJavascript(MacroScripts.buildRecorderScript(), null)
                }
                if (!url.isNullOrBlank()) {
                    onPageUpdated(tab.tabId, url, view?.title ?: url)
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                super.onReceivedTitle(view, title)
                if (!title.isNullOrBlank()) {
                    onPageUpdated(tab.tabId, view?.url ?: tab.url, title)
                }
            }
        }

        activeViews[tab.tabId] = wv
        onAttachToContainer(wv)
        wv.loadUrl(tab.url.ifBlank { "https://www.google.com" })
        return wv
    }

    fun trimBackgroundMemory(activeTabId: String?) {
        val toEvict = activeViews.keys.filter { it != activeTabId }
        for (id in toEvict) {
            activeViews.remove(id)?.let { destroyWebViewCleanly(it) }
        }
        activeTabId?.let { id ->
            try { activeViews[id]?.clearCache(false) } catch (_: Exception) {}
        }
    }

    private fun destroyWebViewCleanly(wv: WebView) {
        try {
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.onPause()
            wv.removeJavascriptInterface("CappibaraMacro")
            wv.clearHistory()
            wv.clearCache(false)
            wv.loadUrl("about:blank")
            wv.removeAllViews()
            wv.destroy()
        } catch (_: Exception) {}
    }

    fun getLiveWebView(tabId: String): WebView? = activeViews[tabId]

    fun destroyTab(tabId: String) {
        val wv = activeViews.remove(tabId) ?: return
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.stopLoading()
        wv.destroy()
    }

    fun destroyAll() {
        activeViews.values.forEach { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.destroy()
        }
        activeViews.clear()
    }
}
