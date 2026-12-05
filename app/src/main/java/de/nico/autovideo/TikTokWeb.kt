package de.nico.autovideo

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * TikTok als Webseite in einer eingebauten Webansicht (wie AA Browser).
 * Anmeldung bleibt über Cookies gespeichert. Videos lassen sich im Vollbild zeigen.
 *
 * Damit die Anmeldung nicht in einem schwarzen Bild endet:
 * - Die Webansicht gibt sich als normales Chrome aus (Kennung ohne "wv",
 *   kein "X-Requested-With"-Header), sonst blockieren TikTok und Google den Login.
 * - Anmelde-Fenster (Google, Facebook, Apple …) öffnen sich als eigenes Fenster
 *   über der Seite und schließen sich danach wieder.
 * - Bleibt die Seite nach dem Login leer, wird automatisch die Startseite geladen.
 * - Stürzt der Seiten-Prozess ab (z. B. zu wenig Speicher), wird die Webansicht neu aufgebaut.
 */
class TikTokWeb(
    private val context: Context,
    initialWebView: WebView,
    private val container: FrameLayout,
    private val onFullscreenChanged: (Boolean) -> Unit
) {
    companion object {
        const val HOME = "https://www.tiktok.com/foryou"
        private const val BLANK_CHECK_MS = 5_000L
        private const val CHROME_FALLBACK = "131.0.0.0"
        private const val POPUP_SETTLE_MS = 4_000L

        /** Seiten, auf denen gerade eine Anmeldung läuft: dort nie automatisch wegnavigieren. */
        private val LOGIN_HINTS = listOf(
            "login", "passport", "signup", "oauth", "auth", "redirect", "verify", "captcha", "sso"
        )

        fun isLoginUrl(url: String?): Boolean {
            if (url == null) return false
            val u = url.lowercase()
            return LOGIN_HINTS.any { u.contains(it) }
        }
    }

    var webView: WebView = initialWebView
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var popup: WebView? = null
    private var blankRetries = 0
    private val mobileUa: String
    private val desktopUa: String

    var desktop: Boolean
        get() = prefs().getBoolean("tiktok_desktop", false)
        set(value) {
            prefs().edit().putBoolean("tiktok_desktop", value).apply()
            webView.settings.userAgentString = userAgent()
            blankRetries = 0
            webView.reload()
        }

    /** Bildgröße: 0 = Normal (wie TikTok), 1 = Groß (ganzes Video, maximal), 2 = Füllen (bis zum Rand). */
    var fillMode: Int
        get() = prefs().getInt("tiktok_fill", 0)
        set(value) {
            prefs().edit().putInt("tiktok_fill", value).apply()
            applyFill()
        }

    private fun prefs() =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    init {
        // Kennung wie ein normales Chrome bauen (gleiche Chrome-Version wie die Webansicht).
        val defaultUa = try {
            WebSettings.getDefaultUserAgent(context)
        } catch (e: Exception) {
            ""
        }
        val chrome = Regex("Chrome/([\\d.]+)").find(defaultUa)?.groupValues?.get(1)
            ?: CHROME_FALLBACK
        mobileUa = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$chrome Mobile Safari/537.36"
        desktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$chrome Safari/537.36"

        CookieManager.getInstance().setAcceptCookie(true)
        configure(webView, isPopup = false)

        // Knopf "Bild: …" in der Leiste: Normal → Groß → Füllen
        container.rootView.findViewById<Button>(R.id.webFill)?.let { button ->
            updateFillLabel(button)
            button.setOnClickListener {
                fillMode = (fillMode + 1) % 3
                updateFillLabel(button)
            }
        }
    }

    private fun updateFillLabel(button: Button) {
        button.text = when (fillMode) {
            1 -> "Bild: Groß"
            2 -> "Bild: Füllen"
            else -> "Bild: Normal"
        }
    }

    private fun userAgent() = if (desktop) desktopUa else mobileUa

    // ---------- Einrichtung ----------

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    private fun configure(view: WebView, isPopup: Boolean) {
        val s = view.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        s.builtInZoomControls = false
        s.setSupportZoom(false)
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        // Für Anmelde-Fenster (window.open)
        s.javaScriptCanOpenWindowsAutomatically = true
        s.setSupportMultipleWindows(true)
        s.userAgentString = userAgent()

        // Verrät sonst jeder Anfrage, dass es eine App-Webansicht ist
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            try {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet())
            } catch (e: Exception) {
            }
        }

        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.setBackgroundColor(Color.BLACK)
        view.webViewClient = Client(isPopup)
        view.webChromeClient = Chrome(isPopup)
    }

    private inner class Client(private val isPopup: Boolean) : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean {
            val url = request.url
            when (url.scheme?.lowercase()) {
                "http", "https", "about", "blob", "data", "javascript" -> return false
                "intent" -> {
                    // "In der App öffnen"-Links: wenn es eine Web-Ersatzadresse gibt, die laden
                    val fallback = try {
                        Intent.parseUri(url.toString(), Intent.URI_INTENT_SCHEME)
                            .getStringExtra("browser_fallback_url")
                    } catch (e: Exception) {
                        null
                    }
                    if (fallback != null &&
                        (fallback.startsWith("https://") || fallback.startsWith("http://"))
                    ) {
                        view.loadUrl(fallback)
                    }
                    return true
                }
                // snssdk…, tiktok:// usw. wollen die TikTok-App öffnen: ignorieren
                else -> return true
            }
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (!isPopup) handler.removeCallbacks(blankCheck)
        }

        override fun onPageFinished(view: WebView, url: String?) {
            CookieManager.getInstance().flush()
            if (!isPopup) {
                handler.removeCallbacks(blankCheck)
                handler.postDelayed(blankCheck, BLANK_CHECK_MS)
                applyFill()
            }
        }

        override fun onRenderProcessGone(
            view: WebView,
            detail: RenderProcessGoneDetail
        ): Boolean {
            // Ohne das stürzt die ganze App ab bzw. es bleibt schwarz
            if (isPopup) {
                closePopup(reloadHome = true)
            } else {
                rebuildWebView()
            }
            return true
        }
    }

    private inner class Chrome(private val isPopup: Boolean) : WebChromeClient() {
        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message
        ): Boolean {
            closePopup(reloadHome = false)
            val child = WebView(context)
            configure(child, isPopup = true)
            container.addView(
                child, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            popup = child
            val transport = resultMsg.obj as WebView.WebViewTransport
            transport.webView = child
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) {
            if (window === popup) {
                // Anmelde-Fenster ist fertig. Die Hauptseite schließt den Login jetzt selbst ab
                // (sie bekommt die Daten vom Fenster) – NICHT sofort neu laden, sonst wird das
                // abgebrochen und man ist wieder abgemeldet. Nur falls sie danach auf der
                // Login-Seite hängen bleibt, zur Startseite wechseln.
                closePopup(reloadHome = false)
                handler.postDelayed({
                    if (popup == null && isLoginUrl(webView.url)) {
                        CookieManager.getInstance().flush()
                        webView.loadUrl(HOME)
                    }
                }, POPUP_SETTLE_MS)
            }
        }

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

    // ---------- Bildgröße (Normal / Groß / Füllen) ----------

    /**
     * Legt eine Leinwand über die ganze Seite und malt darauf das gerade laufende Video,
     * je nach Modus so groß wie möglich (ganzes Bild) oder randlos (Ränder werden abgeschnitten).
     * Die Leinwand lässt alle Berührungen durch: Wischen, Tippen zum Pausieren usw. gehen weiter.
     */
    fun applyFill() {
        val mode = when (fillMode) {
            1 -> "'fit'"
            2 -> "'fill'"
            else -> "'normal'"
        }
        webView.evaluateJavascript(FILL_JS.replace("MODE", mode), null)
    }

    private val FILL_JS = """
        (function(){
          if (!window.__av) {
            var c = document.createElement('canvas');
            c.style.cssText = 'position:fixed;left:0;top:0;width:100vw;height:100vh;' +
              'z-index:2147483647;pointer-events:none;background:#000;display:none';
            var ctx = c.getContext('2d');
            var st = { mode: 'normal' };
            window.__av = st;
            var pick = function() {
              var vs = document.querySelectorAll('video');
              var best = null, score = -1, W = innerWidth, H = innerHeight;
              for (var i = 0; i < vs.length; i++) {
                var v = vs[i];
                if (v.readyState < 2 || !v.videoWidth) continue;
                var r = v.getBoundingClientRect();
                var w = Math.max(0, Math.min(r.right, W) - Math.max(r.left, 0));
                var h = Math.max(0, Math.min(r.bottom, H) - Math.max(r.top, 0));
                var sc = w * h + (v.paused ? 0 : 1e9);
                if (sc > score) { score = sc; best = v; }
              }
              return best;
            };
            var frame = function() {
              requestAnimationFrame(frame);
              if (st.mode === 'normal') {
                if (c.style.display !== 'none') c.style.display = 'none';
                return;
              }
              if (!c.isConnected && document.documentElement) document.documentElement.appendChild(c);
              var v = pick();
              if (!v) { c.style.display = 'none'; return; }
              c.style.display = 'block';
              var dpr = window.devicePixelRatio || 1;
              var W = Math.round(innerWidth * dpr), H = Math.round(innerHeight * dpr);
              if (c.width !== W || c.height !== H) { c.width = W; c.height = H; }
              var vw = v.videoWidth, vh = v.videoHeight;
              var s = st.mode === 'fill' ? Math.max(W / vw, H / vh) : Math.min(W / vw, H / vh);
              var dw = vw * s, dh = vh * s;
              ctx.fillStyle = '#000';
              ctx.fillRect(0, 0, W, H);
              try { ctx.drawImage(v, (W - dw) / 2, (H - dh) / 2, dw, dh); } catch (e) {}
            };
            requestAnimationFrame(frame);
          }
          window.__av.mode = MODE;
        })();
    """.trimIndent()

    // ---------- Schwarzes Bild erkennen ----------

    /**
     * Prüft ein paar Sekunden nach dem Laden, ob die Seite sichtbaren Inhalt hat.
     * Wenn nicht (typisch direkt nach der Anmeldung), die Startseite laden (höchstens 2x).
     */
    private val blankCheck = Runnable {
        if (popup != null || customView != null) return@Runnable
        // Während einer Anmeldung nichts anfassen, sonst wird sie abgebrochen
        val current = webView.url
        if (isLoginUrl(current) || (current != null && !current.contains("tiktok.com"))) {
            return@Runnable
        }
        val js = """
            (function(){
              var b = document.body;
              if (!b) return 'blank';
              var text = (b.innerText || '').trim().length;
              var media = document.querySelectorAll('video,img,canvas,svg').length;
              return (text < 3 && media === 0) ? 'blank' : 'ok';
            })();
        """.trimIndent()
        webView.evaluateJavascript(js) { result ->
            if (result?.contains("blank") == true && blankRetries < 2) {
                blankRetries++
                webView.loadUrl(HOME)
            } else if (result?.contains("ok") == true) {
                blankRetries = 0
            }
        }
    }

    // ---------- Hilfen ----------

    private fun closePopup(reloadHome: Boolean) {
        val p = popup ?: return
        popup = null
        container.removeView(p)
        try {
            p.stopLoading()
            p.destroy()
        } catch (e: Exception) {
        }
        CookieManager.getInstance().flush()
        if (reloadHome) {
            blankRetries = 0
            webView.loadUrl(HOME)
        }
    }

    /** Neue Webansicht anlegen, wenn der Seiten-Prozess abgestürzt ist. Login bleibt (Cookies). */
    private fun rebuildWebView() {
        handler.removeCallbacks(blankCheck)
        exitFullscreen()
        closePopup(reloadHome = false)
        val old = webView
        val params = old.layoutParams
        val index = container.indexOfChild(old)
        container.removeView(old)
        try {
            old.destroy()
        } catch (e: Exception) {
        }
        val fresh = WebView(context)
        fresh.id = old.id
        configure(fresh, isPopup = false)
        container.addView(fresh, if (index >= 0) index else 0, params)
        webView = fresh
        blankRetries = 0
        fresh.loadUrl(HOME)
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

    /**
     * "Neu laden": Auf einer leeren oder fremden Seite direkt zur Startseite,
     * sonst die aktuelle Seite neu laden.
     */
    fun reload() {
        closePopup(reloadHome = false)
        blankRetries = 0
        val url = webView.url
        if (url.isNullOrEmpty() || url.startsWith("about:") || !url.contains("tiktok.com")) {
            webView.loadUrl(HOME)
        } else {
            webView.reload()
        }
    }

    fun resume() {
        webView.onResume()
        webView.resumeTimers()
        applyFill()
    }

    /** Videos auf der Seite anhalten (z. B. beim Wechsel zur Videoliste). */
    fun pause() {
        handler.removeCallbacks(blankCheck)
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
        popup?.let {
            if (it.canGoBack()) it.goBack() else closePopup(reloadHome = false)
            return true
        }
        if (webView.canGoBack()) {
            webView.goBack()
            return true
        }
        return false
    }
}
