package de.nico.autovideo

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * TikTok als Webseite in einer eingebauten Webansicht (wie AA Browser).
 * Anmeldung bleibt über Cookies gespeichert. Videos lassen sich im Vollbild zeigen.
 */
class TikTokWeb(
    private val context: Context,
    private val webView: WebView,
    private val container: FrameLayout,
    private val onFullscreenChanged: (Boolean) -> Unit
) {
    companion object {
        const val HOME = "https://www.tiktok.com/foryou"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private val mobileUa: String

    var desktop: Boolean
        get() = prefs().getBoolean("tiktok_desktop", false)
        set(value) {
            prefs().edit().putBoolean("tiktok_desktop", value).apply()
            webView.settings.userAgentString = if (value) DESKTOP_UA else mobileUa
            webView.reload()
        }

    private fun prefs() =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    init {
        // Den "WebView"-Hinweis aus der Kennung entfernen, sonst schickt TikTok
        // oft nur "Bitte App öffnen".
        mobileUa = WebSettings.getDefaultUserAgent(context)
            .replace("; wv", "")
            .replace(Regex("Version/\\d+\\.\\d+ "), "")
        setup()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setup() {
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        s.builtInZoomControls = false
        s.userAgentString = if (desktop) DESKTOP_UA else mobileUa

        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(webView, true)

        webView.setBackgroundColor(android.graphics.Color.BLACK)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val scheme = request.url.scheme ?: return true
                // Links, die die TikTok-App öffnen wollen (intent://, snssdk…), blockieren
                return scheme != "http" && scheme != "https"
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                CookieManager.getInstance().flush()
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customCallback = callback
                container.addView(
                    view, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                onFullscreenChanged(true)
            }

            override fun onHideCustomView() {
                exitFullscreen()
            }
        }
    }

    fun exitFullscreen(): Boolean {
        val v = customView ?: return false
        container.removeView(v)
        customView = null
        customCallback?.onCustomViewHidden()
        customCallback = null
        onFullscreenChanged(false)
        return true
    }

    fun openIfEmpty() {
        if (webView.url.isNullOrEmpty()) webView.loadUrl(HOME)
    }

    fun resume() {
        webView.onResume()
        webView.resumeTimers()
    }

    /** Videos auf der Seite anhalten (z. B. beim Wechsel zur Videoliste). */
    fun pause() {
        exitFullscreen()
        webView.evaluateJavascript(
            "document.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}});",
            null
        )
        webView.onPause()
        CookieManager.getInstance().flush()
    }

    /** Zurück im Verlauf. Gibt false zurück, wenn es nicht weiter zurück geht. */
    fun goBack(): Boolean {
        if (exitFullscreen()) return true
        if (webView.canGoBack()) {
            webView.goBack()
            return true
        }
        return false
    }
}
