package com.albertoc.streamberttv.ui.player

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.max
import kotlin.math.min
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible

/** Plays a provider embed in a hardened WebView, driven by the TV remote (like desktop Streambert). */
class PlayerActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())

    private var webView: WebView? = null
    private var statusView: TextView? = null
    private var tipView: TextView? = null
    private var progress: ProgressBar? = null
    private var overlay: LinearLayout? = null
    private var debugView: TextView? = null
    private var debugScroll: ScrollView? = null
    private var rootLayout: FrameLayout? = null
    private var cursorView: VirtualCursorView? = null
    private var cursorX = 0f
    private var cursorY = 0f
    private var cursorEnabled = false
    private val cursorHideDelayMs = 5_000L
    private val hideCursorRunnable = Runnable { hideCursorVisual() }

    private var debugEnabled = false
    private var webActive = false
    private var embedUrl: String = ""

    private val refreshDebugRunnable = object : Runnable {
        override fun run() {
            if (debugEnabled) {
                debugView?.text = PlayerLog.snapshot(50)
                debugScroll?.fullScroll(ScrollView.FOCUS_DOWN)
                mainHandler.postDelayed(this, 1000)
            }
        }
    }
    private val tryPlayRunnable = object : Runnable {
        override fun run() {
            if (!webActive) return
            webView?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
            webView?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
            mainHandler.postDelayed(this, 2_000)
        }
    }

    private val dismissGateRunnable = object : Runnable {
        override fun run() {
            if (!webActive) return
            webView?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
            mainHandler.postDelayed(this, 800)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        embedUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val sourceId = intent.getStringExtra(EXTRA_SOURCE).orEmpty()
        val subLang = intent.getStringExtra(EXTRA_SUBTITLE_LANG) ?: "en"
        debugEnabled = intent.getBooleanExtra(EXTRA_PLAYER_DEBUG, false)

        PlayerLog.configure(this, debugEnabled)
        if (debugEnabled) PlayerLog.clear()
        PlayerLog.i("start title=$title source=$sourceId sub=$subLang")

        if (embedUrl.isBlank()) {
            Toast.makeText(this, "Missing stream URL", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val root = FrameLayout(this)
        rootLayout = root
        setContentView(root)

        webView = buildWebView()
        root.addView(webView)

        // Virtual mouse for WebView ads (D-pad moves, OK clicks under tip).
        cursorView = VirtualCursorView(this).apply {
            layoutParams = FrameLayout.LayoutParams(72, 72)
            isVisible = false
            isClickable = false
            isFocusable = false
            elevation = 64f
        }
        root.addView(cursorView)

        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 28, 48, 28)
            setBackgroundColor(0xCC0B0F14.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP,
            )
        }
        statusView = text(18f, 0xFFF5F7FA.toInt(), "Preparing playback…")
        tipView = text(
            14f, 0xFF9AA4B2.toInt(),
            "Menu = controls" + if (debugEnabled) " · Debug log on (also in app files)" else "",
        )
        progress = ProgressBar(this).apply { isIndeterminate = true; setPadding(0, 16, 0, 0) }
        overlay!!.addView(statusView)
        overlay!!.addView(tipView)
        overlay!!.addView(progress)
        root.addView(overlay)

        if (debugEnabled) {
            debugScroll = ScrollView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    280,
                    Gravity.BOTTOM,
                )
                setBackgroundColor(0x99000000.toInt())
                debugView = TextView(this@PlayerActivity).apply {
                    setTextColor(0xFFB6F3C2.toInt())
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                    setPadding(24, 16, 24, 16)
                    text = "debug…"
                }
                addView(debugView)
            }
            root.addView(debugScroll)
            mainHandler.post(refreshDebugRunnable)
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // First Back closes the ad banner; second exits.
                    if (webActive && !webBackConsumedOverlay) {
                        webBackConsumedOverlay = true
                        webOverlayRemote("close")
                        webView?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                        tipView?.text = "Tried closing ad. Cursor: move to OK./X · OK clicks · Back again exits"
                        overlay?.isVisible = true
                        showVirtualCursor()
                        mainHandler.postDelayed({
                            overlay?.isVisible = false
                            webBackConsumedOverlay = false
                        }, 4_000)
                        PlayerLog.i("back-close-overlay")
                        return
                    }
                    PlayerLog.i("back-finish")
                    finish()
                }
            },
        )

        title.takeIf { it.isNotBlank() }?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }

        PlayerLog.i("web-player source=$sourceId")
        showWebPlayer(embedUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(): WebView =
        WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(2, 2, Gravity.TOP or Gravity.START)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.userAgentString = USER_AGENT
            // Desktop denies popups + notification prompts from embeds.
            webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?,
                ): Boolean {
                    PlayerLog.w("popup-denied")
                    return false
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request == null) return
                    val grant = request.resources
                        .filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
                        .toTypedArray()
                    if (grant.isNotEmpty()) {
                        PlayerLog.i("permission-grant protected-media")
                        request.grant(grant)
                    } else {
                        PlayerLog.w("permission-deny ${request.resources.joinToString()}")
                        request.deny()
                    }
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: android.webkit.GeolocationPermissions.Callback?,
                ) {
                    callback?.invoke(origin, false, false)
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val allow = WebPlayerHardening.shouldAllowNavigation(request, embedUrl)
                    if (!allow) {
                        // Silent block — tip was confusing when CC/gear sat under an ad layer.
                        PlayerLog.w("nav-blocked main=${request?.isForMainFrame} ${request?.url}")
                        return true
                    }
                    return false
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): android.webkit.WebResourceResponse? {
                    val url = request?.url?.toString().orEmpty()
                    if (url.isNotBlank() && WebPlayerHardening.isBlocked(url)) {
                        PlayerLog.i("ad-blocked ${hostOf(url)}")
                        return WebPlayerHardening.blockedResponse()
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    // Stub Notification ASAP so fake "PERMITIR" gates never arm.
                    view?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    PlayerLog.i("page-finished ${url?.take(120)}")
                    val page = url ?: embedUrl
                    // If we somehow left the embed, bounce back instead of showing a blank/ad page.
                    if (webActive && embedUrl.isNotBlank() &&
                        !WebPlayerHardening.isAllowedPlayerPage(page, embedUrl)
                    ) {
                        PlayerLog.w("escaped-embed-reload from=${page.take(120)}")
                        view?.loadUrl(embedUrl)
                        return
                    }
                    view?.evaluateJavascript(WebPlayerHardening.injectScript(page), null)
                    view?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                    view?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
                    mainHandler.postDelayed({
                        view?.evaluateJavascript(WebPlayerHardening.injectScript(page), null)
                        view?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                        view?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
                    }, 1200)
                }
            }
            isVisible = false
        }

    private fun showWebPlayer(url: String) {
        webActive = true
        progress?.isVisible = false
        statusView?.text = "Web player. Use cursor: D-pad move · OK click"
        tipView?.text =
            "Rewind/FF seek · hold ←/→ seek · cursor ↑↓←→ · OK click · short ←/→ audio/subs when cursor hidden"
        PlayerLog.i("web-player url=${url.take(140)}")
        webView?.layoutParams = matchParent()
        webView?.isVisible = true
        webView?.loadUrl(url)
        overlay?.isVisible = true
        enableVirtualCursor()
        // Don't leave the banner stealing focus — dismiss soon and focus WebView.
        mainHandler.postDelayed({
            overlay?.isVisible = false
            showVirtualCursor()
            webView?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
            webView?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
            PlayerLog.i("web-focus-tryplay")
        }, 2_500)
        mainHandler.removeCallbacks(tryPlayRunnable)
        mainHandler.postDelayed(tryPlayRunnable, 3_000)
        // Keep clearing Aether-style age/push gates for a while after load.
        mainHandler.removeCallbacks(dismissGateRunnable)
        mainHandler.post(dismissGateRunnable)
        // Provider interstitials can appear late; keep clearing for ~45s.
        mainHandler.postDelayed({ mainHandler.removeCallbacks(dismissGateRunnable) }, 45_000)
    }

    private var webBackConsumedOverlay = false

    private fun webOverlayRemote(action: String) {
        webView?.evaluateJavascript(WebPlayerHardening.overlayRemoteScript(action)) { result ->
            PlayerLog.i("overlay-nav action=$action result=$result")
        }
    }

    private fun enableVirtualCursor() {
        cursorEnabled = true
        val root = rootLayout ?: return
        root.post {
            cursorX = root.width / 2f
            cursorY = root.height / 2f
            // Visible briefly so it’s discoverable, then auto-hides if unused.
            showVirtualCursor()
        }
        rootLayout?.isFocusable = true
        rootLayout?.isFocusableInTouchMode = true
        rootLayout?.requestFocus()
    }

    private fun showVirtualCursor() {
        if (!cursorEnabled) return
        val cursor = cursorView ?: return
        cursor.isVisible = true
        positionCursor()
        // Keep activity/root focused so D-pad reaches onKeyDown (WebView eats keys otherwise).
        rootLayout?.isFocusable = true
        rootLayout?.isFocusableInTouchMode = true
        rootLayout?.requestFocus()
        scheduleCursorHide()
    }

    private fun hideCursorVisual() {
        cursorView?.isVisible = false
        mainHandler.removeCallbacks(hideCursorRunnable)
    }

    private fun scheduleCursorHide() {
        mainHandler.removeCallbacks(hideCursorRunnable)
        if (cursorEnabled) {
            mainHandler.postDelayed(hideCursorRunnable, cursorHideDelayMs)
        }
    }

    private fun positionCursor() {
        val cursor = cursorView ?: return
        val root = rootLayout ?: return
        val size = cursor.width.takeIf { it > 0 } ?: 72
        val maxX = max(0f, (root.width - size).toFloat())
        val maxY = max(0f, (root.height - size).toFloat())
        // Tip of pointer is near top-left of the drawable.
        cursorX = cursorX.coerceIn(0f, max(0f, root.width - 1f))
        cursorY = cursorY.coerceIn(0f, max(0f, root.height - 1f))
        cursor.x = min(maxX, max(0f, cursorX))
        cursor.y = min(maxY, max(0f, cursorY))
        cursor.bringToFront()
        overlay?.bringToFront()
        debugScroll?.bringToFront()
    }

    private fun moveCursor(dx: Float, dy: Float) {
        if (!cursorEnabled) return
        cursorX += dx
        cursorY += dy
        showVirtualCursor()
    }

    private fun cursorStep(event: KeyEvent?): Float {
        val density = resources.displayMetrics.density
        val base = 18f * density
        val repeat = event?.repeatCount ?: 0
        return when {
            repeat > 20 -> base * 4.5f
            repeat > 10 -> base * 3f
            repeat > 4 -> base * 2f
            else -> base
        }
    }

    /** Click under the cursor after disarming invisible ad layers over the controls. */
    private fun clickAtCursor() {
        val wv = webView ?: return
        val root = rootLayout ?: return
        showVirtualCursor()
        val density = resources.displayMetrics.density
        val tipX = cursorX + 4f * density
        val tipY = cursorY + 4f * density

        val locRoot = IntArray(2)
        val locWv = IntArray(2)
        root.getLocationOnScreen(locRoot)
        wv.getLocationOnScreen(locWv)
        val xInWeb = tipX + locRoot[0] - locWv[0]
        val yInWeb = tipY + locRoot[1] - locWv[1]

        PlayerLog.i("cursor-click x=${tipX.toInt()} y=${tipY.toInt()} web=${xInWeb.toInt()},${yInWeb.toInt()}")

        // Disarm overlays first, then touch — avoids CC/gear clicks hitting ad links.
        wv.evaluateJavascript(WebPlayerHardening.disarmOverlaysScript()) { disarmResult ->
            PlayerLog.i("cursor-disarm $disarmResult")
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, xInWeb, yInWeb, 0)
            val up = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, xInWeb, yInWeb, 0)
            try {
                wv.dispatchTouchEvent(down)
                wv.dispatchTouchEvent(up)
            } catch (t: Throwable) {
                PlayerLog.w("cursor-touch-fail ${t.message}")
            } finally {
                down.recycle()
                up.recycle()
            }
            cursorView?.flash()
            mainHandler.postDelayed({
                wv.evaluateJavascript(WebPlayerHardening.rearmOverlaysScript(), null)
            }, 600)
        }
    }

    private fun cycleWebLanguage(audio: Boolean) {
        val kind = if (audio) "audio" else "text"
        PlayerLog.i("web-cycle-$kind")
        webView?.evaluateJavascript(WebPlayerHardening.cycleWebTrackScript(kind)) { raw ->
            val msg = raw?.trim('"')?.replace("\\u003E", ">")?.replace("\\/", "/") ?: "…"
            PlayerLog.i("web-cycle-result $msg")
            statusView?.text = msg
            tipView?.text = if (audio) {
                "Audio cycled. ← again for next · → for subtitles · Rewind/FF or hold ←/→ to seek"
            } else {
                "Subtitles cycled. → again for next · ← for audio · Rewind/FF or hold ←/→ to seek"
            }
            overlay?.isVisible = true
            mainHandler.postDelayed({ overlay?.isVisible = false }, 2_800)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private var lastSeekAtMs = 0L

    /** Seek the web embed. Positive = forward. */
    private fun seekBy(deltaSeconds: Int) {
        if (deltaSeconds == 0 || !webActive) return
        val now = SystemClock.uptimeMillis()
        // Key-repeat can fire very fast; throttle so WebView JS isn't flooded.
        if (now - lastSeekAtMs < 280L) return
        lastSeekAtMs = now
        PlayerLog.i("web-seek ${deltaSeconds}s")
        webView?.evaluateJavascript(WebPlayerHardening.seekByScript(deltaSeconds)) { raw ->
            val msg = raw?.trim('"')?.replace("\\u003E", ">")?.replace("\\/", "/") ?: "Seek…"
            PlayerLog.i("web-seek-result $msg")
            statusView?.text = msg
            tipView?.text = "Rewind / FF · or hold ← / → to seek · short ←/→ = audio/subs when cursor hidden"
            overlay?.isVisible = true
            mainHandler.postDelayed({ overlay?.isVisible = false }, 1_800)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun seekStepForRepeat(event: KeyEvent?): Int {
        val repeat = event?.repeatCount ?: 0
        return when {
            repeat >= 20 -> 30
            repeat >= 8 -> 20
            else -> 10
        }
    }

    private class VirtualCursorView(context: android.content.Context) : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE50914.toInt(); style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3f * resources.displayMetrics.density
        }
        private val path = Path()
        private var flashUntil = 0L

        fun flash() {
            flashUntil = SystemClock.uptimeMillis() + 120
            invalidate()
            postDelayed({ invalidate() }, 130)
        }

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            path.reset()
            path.moveTo(2f * d, 2f * d)
            path.lineTo(2f * d, 28f * d)
            path.lineTo(10f * d, 22f * d)
            path.lineTo(16f * d, 34f * d)
            path.lineTo(20f * d, 32f * d)
            path.lineTo(14f * d, 20f * d)
            path.lineTo(24f * d, 20f * d)
            path.close()
            if (SystemClock.uptimeMillis() < flashUntil) {
                fill.color = 0xFFFFFFFF.toInt()
            } else {
                fill.color = 0xFFE50914.toInt()
            }
            canvas.drawPath(path, fill)
            canvas.drawPath(path, stroke)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Cursor mode must win over WebView focus, otherwise D-pad never moves the pointer.
        if (cursorEnabled && webActive && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
                KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_CAPTIONS,
                KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK,
                -> {
                    if (onKeyDown(event.keyCode, event)) return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!webActive) return super.onKeyDown(keyCode, event)
        val repeat = event?.repeatCount ?: 0
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                // Only one click per press (ignore key repeat).
                if (repeat > 0) return true
                overlay?.isVisible = false
                showVirtualCursor()
                clickAtCursor()
                // Don't auto-nuke the page after a control click — that caused black screens.
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (repeat > 0) return true
                clickAtCursor()
                webView?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            -> {
                seekBy(-seekStepForRepeat(event))
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            -> {
                seekBy(seekStepForRepeat(event))
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                when {
                    // Hold ← to rewind (works with or without cursor).
                    repeat > 0 -> seekBy(-seekStepForRepeat(event))
                    cursorView?.isVisible == true -> moveCursor(-cursorStep(event), 0f)
                    else -> cycleWebLanguage(audio = true)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                when {
                    repeat > 0 -> seekBy(seekStepForRepeat(event))
                    cursorView?.isVisible == true -> moveCursor(cursorStep(event), 0f)
                    else -> cycleWebLanguage(audio = false)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                moveCursor(0f, -cursorStep(event))
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                moveCursor(0f, cursorStep(event))
                return true
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (!webBackConsumedOverlay) {
                    webBackConsumedOverlay = true
                    webOverlayRemote("close")
                    webView?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                    tipView?.text = "Tried closing ad. Move cursor to OK./X · OK clicks · Back again exits"
                    overlay?.isVisible = true
                    showVirtualCursor()
                    mainHandler.postDelayed({
                        overlay?.isVisible = false
                        webBackConsumedOverlay = false
                    }, 4_000)
                    return true
                }
            }
            KeyEvent.KEYCODE_CAPTIONS -> {
                if (repeat == 0) cycleWebLanguage(audio = false)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> {
                if (repeat == 0) cycleWebLanguage(audio = true)
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> {
                overlay?.isVisible = !(overlay?.isVisible ?: false)
                if (debugEnabled) debugScroll?.isVisible = overlay?.isVisible == true
                if (overlay?.isVisible == true) {
                    tipView?.text =
                        "Rewind/FF seek · hold ←/→ seek · short ←/→ audio/subs (cursor hidden) · OK clicks"
                } else {
                    showVirtualCursor()
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun text(size: Float, color: Int, value: String) =
        TextView(this).apply {
            textSize = size
            setTextColor(color)
            text = value
            setPadding(0, 6, 0, 0)
        }

    private fun matchParent() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    )

    private fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull() ?: url.take(40)

    override fun onDestroy() {
        mainHandler.removeCallbacks(tryPlayRunnable)
        mainHandler.removeCallbacks(dismissGateRunnable)
        mainHandler.removeCallbacks(hideCursorRunnable)
        mainHandler.removeCallbacks(refreshDebugRunnable)
        PlayerLog.i("destroy")
        webView?.apply {
            loadUrl("about:blank")
            stopLoading()
            destroy()
        }
        webView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_SUBTITLE_LANG = "subtitleLang"
        const val EXTRA_PLAYER_DEBUG = "playerDebug"

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
}
