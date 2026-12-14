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
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.albertoc.streamberttv.data.source.HiAnimeResolver
import com.albertoc.streamberttv.data.source.PlayerSources
import com.albertoc.streamberttv.data.source.ResolvedStream
import com.albertoc.streamberttv.data.source.SubtitleLanguages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Playback modes (aligned with desktop Streambert):
 * - web / auto: hardened provider embed WebView (primary path)
 * - exo: native ExoPlayer only (experimental; HiAnime HLS when selected)
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private val scope = CoroutineScope(Job() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var webView: WebView? = null
    private var statusView: TextView? = null
    private var qualityView: TextView? = null
    private var subsView: TextView? = null
    private var tipView: TextView? = null
    private var modeView: TextView? = null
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

    private var preferredQuality = "auto"
    private var preferredSubLang = "en"
    private var playerMode = MODE_AUTO
    private var debugEnabled = false

    private var videoChoices: List<VideoChoice> = emptyList()
    private var choiceIndex = 0
    private var textChoices: List<TextChoice> = emptyList()
    private var textIndex = 0
    private var streamLocked = false
    private var usingExo = false
    private var qualityApplied = false
    private var textApplied = false
    private var textEnabled = true
    private var webFallbackUsed = false
    private var embedUrl: String = ""
    private var externalSubtitleCount = 0

    private val playlistCandidates = LinkedHashMap<String, Candidate>()
    private val subtitleCandidates = LinkedHashMap<String, String>()

    private val pickBestRunnable = Runnable { lockBestCandidate() }
    private val refreshDebugRunnable = object : Runnable {
        override fun run() {
            if (debugEnabled) {
                debugView?.text = PlayerLog.snapshot(50)
                debugScroll?.fullScroll(ScrollView.FOCUS_DOWN)
                mainHandler.postDelayed(this, 1000)
            }
        }
    }
    private val muteWebMediaRunnable = object : Runnable {
        override fun run() {
            if (streamLocked || usingExo || playerMode == MODE_WEB) return
            webView?.evaluateJavascript(WebPlayerHardening.muteAndPauseScript(), null)
            if (!streamLocked && !usingExo) {
                mainHandler.postDelayed(this, 700)
            }
        }
    }
    private val tryPlayRunnable = object : Runnable {
        override fun run() {
            if (!webFallbackUsed || usingExo) return
            webView?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
            webView?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
            mainHandler.postDelayed(this, 2_000)
        }
    }

    private val dismissGateRunnable = object : Runnable {
        override fun run() {
            if (!webFallbackUsed || usingExo) return
            webView?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
            mainHandler.postDelayed(this, 800)
        }
    }

    private val sniffTimeout = Runnable {
        if (streamLocked) return@Runnable
        PlayerLog.w("sniff-timeout candidates=${playlistCandidates.size} subs=${subtitleCandidates.size}")
        when (playerMode) {
            MODE_EXO -> failNative("Timed out waiting for a direct stream")
            else -> showWebFallback(reason = "sniff-timeout")
        }
    }

    private data class Candidate(val stream: ResolvedStream, val score: Int)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        embedUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val sourceId = intent.getStringExtra(EXTRA_SOURCE).orEmpty()
        preferredQuality = intent.getStringExtra(EXTRA_QUALITY) ?: "auto"
        preferredSubLang = intent.getStringExtra(EXTRA_SUBTITLE_LANG) ?: "en"
        playerMode = intent.getStringExtra(EXTRA_PLAYER_MODE) ?: MODE_WEB
        debugEnabled = intent.getBooleanExtra(EXTRA_PLAYER_DEBUG, false)
        val isAnime = intent.getBooleanExtra(EXTRA_IS_ANIME, false)
        val episode = intent.getIntExtra(EXTRA_EPISODE, 1)
        val animeAudio = intent.getStringExtra(EXTRA_ANIME_AUDIO) ?: "sub"

        PlayerLog.configure(this, debugEnabled)
        if (debugEnabled) PlayerLog.clear()
        PlayerLog.i("start title=$title source=$sourceId mode=$playerMode quality=$preferredQuality sub=$preferredSubLang")

        if (embedUrl.isBlank() && sourceId != "hianime") {
            Toast.makeText(this, "Missing stream URL", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val root = FrameLayout(this)
        rootLayout = root
        setContentView(root)

        playerView = PlayerView(this).apply {
            layoutParams = matchParent()
            useController = true
            controllerShowTimeoutMs = 4500
            subtitleView?.setStyle(
                CaptionStyleCompat(
                    Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT,
                    CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null,
                ),
            )
            subtitleView?.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22f)
            isVisible = false
        }
        root.addView(playerView)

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
        modeView = text(14f, 0xFF9AA4B2.toInt(), "Mode: ${modeLabel(playerMode)}")
        tipView = text(
            14f, 0xFF9AA4B2.toInt(),
            "↑/↓ quality · ←/→ subtitle lang · Menu=controls" +
                if (debugEnabled) " · Debug log on (also in app files)" else "",
        )
        qualityView = focusableLabel("Quality: …") { cycleQuality() }
        subsView = focusableLabel("Subtitles: …") { cycleSubtitleLanguage() }
        progress = ProgressBar(this).apply { isIndeterminate = true; setPadding(0, 16, 0, 0) }
        overlay!!.addView(statusView)
        overlay!!.addView(modeView)
        overlay!!.addView(tipView)
        overlay!!.addView(qualityView)
        overlay!!.addView(subsView)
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
                    if (usingExo && playerView?.isControllerFullyVisible == true) {
                        playerView?.hideController()
                        return
                    }
                    // In web mode, first Back closes the ad banner; second exits.
                    if (webFallbackUsed && !usingExo && !webBackConsumedOverlay) {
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

        val source = PlayerSources.byId(sourceId)
        when {
            // Explicit native mode, or HiAnime with native HLS selected.
            playerMode == MODE_EXO || (source.nativeHls && playerMode != MODE_WEB) -> {
                if (source.nativeHls || (isAnime && sourceId == "hianime")) {
                    statusView?.text = "Resolving HiAnime HLS…"
                    PlayerLog.i("hianime-resolve ep=$episode audio=$animeAudio")
                    scope.launch {
                        val result = runCatching {
                            withContext(Dispatchers.IO) {
                                HiAnimeResolver().resolve(title, episode.coerceAtLeast(1), animeAudio)
                            }
                        }
                        result.onSuccess {
                            streamLocked = true
                            PlayerLog.i("hianime-ok url=${it.url.take(120)}")
                            startExo(it)
                        }.onFailure {
                            PlayerLog.e("hianime-fail", it)
                            if (embedUrl.isNotBlank() && playerMode != MODE_EXO) {
                                showWebPlayer(embedUrl, reason = "hianime-fail")
                            } else {
                                failNative("HiAnime failed: ${it.message}")
                            }
                        }
                    }
                } else if (embedUrl.isNotBlank()) {
                    // Experimental: sniff → Exo only when user forced Native.
                    startSniff(embedUrl)
                } else {
                    failNative("Native mode needs a stream URL")
                }
            }
            // Desktop Streambert path: provider embed in a hardened WebView.
            embedUrl.isNotBlank() -> {
                PlayerLog.i("desktop-like-web source=$sourceId mode=$playerMode")
                showWebPlayer(embedUrl, reason = "streambert-webview")
            }
            else -> failNative("Missing embed URL")
        }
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
                    if (url.isBlank()) return super.shouldInterceptRequest(view, request)
                    if (WebPlayerHardening.isBlocked(url)) {
                        PlayerLog.i("ad-blocked ${hostOf(url)}")
                        return WebPlayerHardening.blockedResponse()
                    }
                    val headers = request?.requestHeaders.orEmpty()
                    if (playerMode != MODE_WEB && !streamLocked) {
                        if (looksLikeSubtitle(url)) {
                            mainHandler.post { onSubtitleFound(url) }
                        } else if (looksLikePlaylist(url) || looksLikeMp4(url)) {
                            mainHandler.post {
                                onPlaylistCandidate(
                                    ResolvedStream(
                                        url = url,
                                        referer = headers["Referer"] ?: headers["referer"],
                                        origin = headers["Origin"] ?: headers["origin"],
                                        userAgent = USER_AGENT,
                                    ),
                                )
                            }
                        }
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
                    if (webFallbackUsed && embedUrl.isNotBlank() &&
                        !WebPlayerHardening.isAllowedPlayerPage(page, embedUrl)
                    ) {
                        PlayerLog.w("escaped-embed-reload from=${page.take(120)}")
                        view?.loadUrl(embedUrl)
                        return
                    }
                    view?.evaluateJavascript(WebPlayerHardening.injectScript(page), null)
                    view?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                    if (webFallbackUsed || !usingExo && streamLocked) {
                        view?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
                        mainHandler.postDelayed({
                            view?.evaluateJavascript(WebPlayerHardening.injectScript(page), null)
                            view?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                            view?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
                        }, 1200)
                    } else if (!usingExo && !streamLocked) {
                        view?.evaluateJavascript(WebPlayerHardening.muteAndPauseScript(), null)
                    }
                }
            }
            isVisible = false
        }

    private fun startSniff(url: String) {
        streamLocked = false
        playlistCandidates.clear()
        subtitleCandidates.clear()
        qualityApplied = false
        textApplied = false
        PlayerLog.i("sniff-start mode=$playerMode")
        statusView?.text = "Finding stream (native)…"
        // Keep WebView invisible during sniff — never show marketing pages here.
        webView?.layoutParams = FrameLayout.LayoutParams(2, 2, Gravity.TOP or Gravity.START)
        webView?.isVisible = false
        webView?.loadUrl(url)
        mainHandler.removeCallbacks(muteWebMediaRunnable)
        mainHandler.post(muteWebMediaRunnable)
        mainHandler.removeCallbacks(sniffTimeout)
        mainHandler.removeCallbacks(pickBestRunnable)
        mainHandler.postDelayed(sniffTimeout, 18_000)
    }

    private fun onSubtitleFound(url: String) {
        if (streamLocked && usingExo) return
        val lang = guessLang(url)
        subtitleCandidates.putIfAbsent(url, lang)
        externalSubtitleCount = subtitleCandidates.size
        PlayerLog.i("sub-candidate lang=$lang")
        updateSubsLabel()
    }

    private fun onPlaylistCandidate(stream: ResolvedStream) {
        if (streamLocked) return
        val url = stream.url
        if (url.contains("chunk", true) || url.contains("/seg", true) || url.contains("segment", true)) {
            return
        }
        val score = scorePlaylist(url)
        val existing = playlistCandidates[url]
        if (existing == null || score > existing.score) {
            playlistCandidates[url] = Candidate(stream, score)
            PlayerLog.i("stream-candidate score=$score ${url.take(140)}")
        }
        statusView?.text = "Found ${playlistCandidates.size} stream candidate(s)…"
        mainHandler.removeCallbacks(pickBestRunnable)
        mainHandler.postDelayed(pickBestRunnable, 2_200)
    }

    private fun lockBestCandidate() {
        if (streamLocked) return
        val best = playlistCandidates.values.maxByOrNull { it.score } ?: return
        streamLocked = true
        mainHandler.removeCallbacks(sniffTimeout)
        mainHandler.removeCallbacks(pickBestRunnable)
        val sub = pickSubtitleUrl()
        PlayerLog.i("stream-lock score=${best.score} sub=${sub != null} ${best.stream.url.take(140)}")
        statusView?.text = "Starting native player…"
        startExo(best.stream.copy(subtitleUrl = sub ?: best.stream.subtitleUrl))
    }

    private fun pickSubtitleUrl(): String? {
        if (subtitleCandidates.isEmpty()) return null
        val preferred = preferredSubLang.lowercase()
        return subtitleCandidates.entries.firstOrNull { (_, lang) ->
            lang.equals(preferred, true) || lang.startsWith(preferred)
        }?.key
            ?: subtitleCandidates.entries.firstOrNull { (_, lang) -> lang.startsWith("en") }?.key
            ?: subtitleCandidates.keys.first()
    }

    private fun startExo(stream: ResolvedStream) {
        hideVirtualCursor()
        releasePlayer()
        killWebViewPlayback()
        PlayerLog.i("exo-start")

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(stream.userAgent ?: USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(12_000)
            .setDefaultRequestProperties(
                buildMap {
                    stream.referer?.let { put("Referer", it) }
                    stream.origin?.let { put("Origin", it) }
                    put("Accept", "*/*")
                },
            )

        val subtitleConfigs = buildList {
            val urls = linkedSetOf<String>()
            stream.subtitleUrl?.let { urls += it }
            urls += subtitleCandidates.keys
            for (sub in urls) {
                add(
                    MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(sub))
                        .setMimeType(mimeForSubtitle(sub))
                        .setLanguage(guessLang(sub).ifBlank { preferredSubLang })
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .setRoleFlags(C.ROLE_FLAG_SUBTITLE)
                        .build(),
                )
            }
        }

        val mediaItem = MediaItem.Builder()
            .setUri(stream.url)
            .apply {
                if (stream.url.contains("m3u8", true)) setMimeType(MimeTypes.APPLICATION_M3U8)
                if (subtitleConfigs.isNotEmpty()) setSubtitleConfigurations(subtitleConfigs)
            }
            .build()

        val selector = DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                .setPreferredTextLanguage(if (preferredSubLang == "off") "en" else preferredSubLang)
                .setSelectUndeterminedTextLanguage(true)
                .setTunnelingEnabled(false)
                .build()
        }

        val exo = ExoPlayer.Builder(this)
            .setTrackSelector(selector)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(3_000, 30_000, 1_500, 3_000)
                    .build(),
            )
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setSkipSilenceEnabled(false)
            .build()

        player = exo
        playerView?.player = exo
        playerView?.isVisible = true
        usingExo = true
        textEnabled = preferredSubLang != "off"
        textApplied = false
        qualityApplied = false
        updateSubsLabel()

        exo.addListener(
            object : Player.Listener {
                override fun onTracksChanged(tracks: Tracks) {
                    refreshVideoChoices(tracks)
                    refreshTextChoices(tracks)
                    if (!qualityApplied) {
                        qualityApplied = true
                        applyPreferredQuality()
                    }
                    if (!textApplied) {
                        textApplied = true
                        applyPreferredSubtitle()
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_BUFFERING -> PlayerLog.i("exo-buffering")
                        Player.STATE_READY -> {
                            progress?.isVisible = false
                            PlayerLog.i("exo-ready")
                            refreshTextChoices(exo.currentTracks)
                            val available = textChoices.count { it.override != null }
                            statusView?.text = if (available > 0) {
                                "Playing (native). Subtitles available ($available)"
                            } else {
                                "Playing (native). No subtitles found for this stream"
                            }
                            updateSubsLabel()
                            overlay?.postDelayed({ if (usingExo) overlay?.isVisible = false }, 5_000)
                        }
                        Player.STATE_ENDED -> PlayerLog.i("exo-ended")
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    PlayerLog.e("exo-error ${error.errorCodeName}", error)
                    progress?.isVisible = false
                    when (playerMode) {
                        MODE_EXO -> failNative("Native player error: ${error.errorCodeName}")
                        else -> showWebFallback(reason = "exo-error-${error.errorCodeName}")
                    }
                }
            },
        )

        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !textEnabled)
            .setPreferredTextLanguage(if (preferredSubLang == "off") "en" else preferredSubLang)
            .setSelectUndeterminedTextLanguage(true)
            .build()

        exo.setMediaItem(mediaItem)
        exo.prepare()
        exo.playWhenReady = true
        qualityView?.requestFocus()
    }

    private fun showWebFallback(reason: String) {
        if (webFallbackUsed) {
            PlayerLog.w("web-fallback-skipped-already-used reason=$reason")
            statusView?.text = "Playback failed ($reason). Check player debug log."
            progress?.isVisible = false
            return
        }
        if (playerMode == MODE_EXO) {
            failNative("Native-only mode; not falling back to web ($reason)")
            return
        }
        if (embedUrl.isBlank()) {
            failNative("No embed URL for web fallback ($reason)")
            return
        }
        showWebPlayer(embedUrl, reason = reason)
    }

    private fun showWebPlayer(url: String, reason: String) {
        webFallbackUsed = true
        streamLocked = true
        mainHandler.removeCallbacks(sniffTimeout)
        mainHandler.removeCallbacks(pickBestRunnable)
        mainHandler.removeCallbacks(muteWebMediaRunnable)
        releasePlayer()
        progress?.isVisible = false
        usingExo = false
        playerView?.isVisible = false
        qualityView?.text = "Quality: provider menu"
        updateSubsLabel()
        statusView?.text = "Web player ($reason). Use cursor: D-pad move · OK click"
        tipView?.text =
            "Rewind/FF seek · hold ←/→ seek · cursor ↑↓←→ · OK click · short ←/→ audio/subs when cursor hidden"
        PlayerLog.i("web-player reason=$reason url=${url.take(140)}")
        webView?.resumeTimers()
        webView?.onResume()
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

    private fun hideVirtualCursor() {
        cursorEnabled = false
        hideCursorVisual()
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
            updateSubsLabel()
            if (!audio) {
                subsView?.text = "Subtitles: $msg"
            }
            mainHandler.postDelayed({ overlay?.isVisible = false }, 2_800)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private var lastSeekAtMs = 0L

    /** Seek web embed or ExoPlayer. Positive = forward. */
    private fun seekBy(deltaSeconds: Int) {
        if (deltaSeconds == 0) return
        val now = SystemClock.uptimeMillis()
        // Key-repeat can fire very fast; throttle so WebView JS isn't flooded.
        if (now - lastSeekAtMs < 280L) return
        lastSeekAtMs = now
        val step = deltaSeconds
        if (usingExo) {
            val exo = player ?: return
            val duration = exo.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
            val target = (exo.currentPosition + step * 1000L).coerceIn(0L, (duration - 250L).coerceAtLeast(0L))
            exo.seekTo(target)
            val label = formatPlayerTime(target) + if (exo.duration > 0) " / ${formatPlayerTime(exo.duration)}" else ""
            val sign = if (step >= 0) "+${step}s" else "${step}s"
            val msg = "Seek $sign → $label"
            PlayerLog.i(msg)
            statusView?.text = msg
            tipView?.text = "Rewind / FF · or hold ← / → to seek"
            overlay?.isVisible = true
            mainHandler.postDelayed({ overlay?.isVisible = false }, 1_800)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }
        if (!webFallbackUsed) return
        PlayerLog.i("web-seek ${step}s")
        webView?.evaluateJavascript(WebPlayerHardening.seekByScript(step)) { raw ->
            val msg = raw?.trim('"')?.replace("\\u003E", ">")?.replace("\\/", "/") ?: "Seek…"
            PlayerLog.i("web-seek-result $msg")
            statusView?.text = msg
            tipView?.text = "Rewind / FF · or hold ← / → to seek · short ←/→ = audio/subs when cursor hidden"
            overlay?.isVisible = true
            mainHandler.postDelayed({ overlay?.isVisible = false }, 1_800)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun formatPlayerTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val s = (totalSec % 60).toInt()
        val m = ((totalSec / 60) % 60).toInt()
        val h = (totalSec / 3600).toInt()
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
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

    private fun failNative(message: String) {
        mainHandler.removeCallbacks(sniffTimeout)
        mainHandler.removeCallbacks(pickBestRunnable)
        progress?.isVisible = false
        statusView?.text = message
        PlayerLog.e(message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        overlay?.isVisible = true
        if (debugEnabled) {
            debugView?.text = PlayerLog.snapshot(80)
        }
    }

    private fun killWebViewPlayback() {
        mainHandler.removeCallbacks(muteWebMediaRunnable)
        webView?.apply {
            evaluateJavascript(WebPlayerHardening.killMediaScript(), null)
            stopLoading()
            loadUrl("about:blank")
            onPause()
            pauseTimers()
            isVisible = false
        }
    }

    private data class VideoChoice(val label: String, val height: Int?, val override: TrackSelectionOverride?)
    private data class TextChoice(val label: String, val language: String?, val override: TrackSelectionOverride?)

    private fun refreshVideoChoices(tracks: Tracks) {
        val choices = mutableListOf(VideoChoice("Auto", null, null))
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val height = format.height.takeIf { it > 0 }
                val bitrate = format.bitrate.takeIf { it > 0 }
                val label = buildString {
                    if (height != null) append("${height}p") else append("Track ${i + 1}")
                    if (bitrate != null) append(" · ${bitrate / 1000}kbps")
                }
                choices += VideoChoice(label, height, TrackSelectionOverride(group.mediaTrackGroup, listOf(i)))
            }
        }
        videoChoices = listOf(choices.first()) +
            choices.drop(1).distinctBy { it.label }.sortedByDescending { it.height ?: 0 }
        if (choiceIndex !in videoChoices.indices) choiceIndex = 0
        qualityView?.text = "Quality: ${videoChoices.getOrNull(choiceIndex)?.label ?: "Auto"} (↑/↓)"
    }

    private fun refreshTextChoices(tracks: Tracks) {
        val choices = mutableListOf(TextChoice("Off", null, null))
        val seen = mutableSetOf<String>()
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val lang = SubtitleLanguages.normalize(format.language).ifBlank {
                    guessLang(format.id.orEmpty() + " " + format.label.orEmpty())
                }
                val key = "${lang}_${format.label}_$i"
                if (!seen.add(key)) continue
                val label = SubtitleLanguages.labelFor(lang.ifBlank { "und" })
                choices += TextChoice(label, lang.ifBlank { null }, TrackSelectionOverride(group.mediaTrackGroup, listOf(i)))
            }
        }
        if (choices.size == 1 && subtitleCandidates.isNotEmpty()) {
            subtitleCandidates.values.distinct().forEach { lang ->
                choices += TextChoice("${SubtitleLanguages.labelFor(lang)} (loading…)", lang, null)
            }
        }
        textChoices = choices
        if (textIndex !in textChoices.indices) textIndex = 0
        updateSubsLabel()
        PlayerLog.i("text-tracks=${textChoices.count { it.override != null }}")
    }

    private fun applyPreferredQuality() {
        if (videoChoices.isEmpty()) return
        val target = when (preferredQuality) {
            "1080" -> 1080
            "720" -> 720
            "480" -> 480
            else -> null
        }
        if (target == null) {
            selectChoice(0, false); return
        }
        val idx = videoChoices.indexOfFirst { it.height != null && it.height <= target }
            .takeIf { it >= 0 } ?: videoChoices.indices.lastOrNull() ?: 0
        selectChoice(idx, false)
    }

    private fun applyPreferredSubtitle() {
        if (preferredSubLang == "off" || !textEnabled) {
            selectTextChoice(0, false); return
        }
        val preferred = preferredSubLang.lowercase()
        val idx = textChoices.indexOfFirst {
            it.override != null && it.language?.startsWith(preferred) == true
        }.takeIf { it >= 0 }
            ?: textChoices.indexOfFirst { it.override != null }.takeIf { it >= 0 }
            ?: 0
        selectTextChoice(idx, false)
    }

    private fun cycleQuality() {
        if (!usingExo || videoChoices.isEmpty()) {
            Toast.makeText(this, "Quality available in native player", Toast.LENGTH_SHORT).show()
            overlay?.isVisible = true
            return
        }
        overlay?.isVisible = true
        selectChoice((choiceIndex + 1) % videoChoices.size, true)
    }

    private fun selectChoice(index: Int, toast: Boolean) {
        val exo = player ?: return
        if (videoChoices.isEmpty()) return
        choiceIndex = index.coerceIn(0, videoChoices.lastIndex)
        val choice = videoChoices[choiceIndex]
        val params = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !textEnabled)
        choice.override?.let { params.setOverrideForType(it) }
        textChoices.getOrNull(textIndex)?.override?.let { params.setOverrideForType(it) }
        exo.trackSelectionParameters = params.build()
        qualityView?.text = "Quality: ${choice.label} (↑/↓)"
        PlayerLog.i("quality=${choice.label}")
        if (toast) Toast.makeText(this, "Quality → ${choice.label}", Toast.LENGTH_SHORT).show()
    }

    private fun cycleSubtitleLanguage() {
        if (!usingExo) {
            Toast.makeText(this, "Subtitle language available in native player", Toast.LENGTH_SHORT).show()
            overlay?.isVisible = true
            updateSubsLabel()
            return
        }
        if (textChoices.size <= 1) {
            overlay?.isVisible = true
            updateSubsLabel()
            Toast.makeText(this, "No subtitle languages found for this stream", Toast.LENGTH_SHORT).show()
            return
        }
        overlay?.isVisible = true
        selectTextChoice((textIndex + 1) % textChoices.size, true)
    }

    private fun selectTextChoice(index: Int, toast: Boolean) {
        val exo = player ?: return
        if (textChoices.isEmpty()) return
        textIndex = index.coerceIn(0, textChoices.lastIndex)
        val choice = textChoices[textIndex]
        textEnabled = choice.override != null
        val params = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !textEnabled)
        choice.override?.let {
            params.setOverrideForType(it)
            choice.language?.let { lang -> params.setPreferredTextLanguage(lang) }
        }
        exo.trackSelectionParameters = params.build()
        updateSubsLabel()
        PlayerLog.i("subtitle=${choice.label}")
        if (toast) Toast.makeText(this, "Subtitles → ${choice.label}", Toast.LENGTH_SHORT).show()
    }

    private fun updateSubsLabel() {
        val available = textChoices.count { it.override != null }
        val current = textChoices.getOrNull(textIndex)
        subsView?.text = when {
            !usingExo -> "Seek: Rewind/FF or hold ←/→ · Subs: short → / Captions · Audio: short ←"
            available == 0 && externalSubtitleCount == 0 -> "Subtitles: none available from this stream"
            available == 0 -> "Subtitles: $externalSubtitleCount file(s) found, loading…"
            current?.override == null -> "Subtitles: Off ($available available) · ←/→"
            else -> "Subtitles: ${current.label} ($available available) · ←/→"
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Cursor mode must win over WebView focus, otherwise D-pad never moves the pointer.
        val inWebCursor = cursorEnabled && webFallbackUsed && !usingExo
        if (inWebCursor && event.action == KeyEvent.ACTION_DOWN) {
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
        val inWeb = webFallbackUsed && !usingExo
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (inWeb) {
                    // Only one click per press (ignore key repeat).
                    if ((event?.repeatCount ?: 0) > 0) return true
                    overlay?.isVisible = false
                    showVirtualCursor()
                    clickAtCursor()
                    // Don't auto-nuke the page after a control click — that caused black screens.
                    return true
                }
            }
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (inWeb) {
                    if ((event?.repeatCount ?: 0) > 0) return true
                    clickAtCursor()
                    webView?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
                    return true
                }
            }
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            -> {
                if (inWeb || usingExo) {
                    seekBy(-seekStepForRepeat(event))
                    return true
                }
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            -> {
                if (inWeb || usingExo) {
                    seekBy(seekStepForRepeat(event))
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (inWeb) {
                    val repeat = event?.repeatCount ?: 0
                    when {
                        // Hold ← to rewind (works with or without cursor).
                        repeat > 0 -> seekBy(-seekStepForRepeat(event))
                        cursorView?.isVisible == true -> moveCursor(-cursorStep(event), 0f)
                        else -> cycleWebLanguage(audio = true)
                    }
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (inWeb) {
                    val repeat = event?.repeatCount ?: 0
                    when {
                        repeat > 0 -> seekBy(seekStepForRepeat(event))
                        cursorView?.isVisible == true -> moveCursor(cursorStep(event), 0f)
                        else -> cycleWebLanguage(audio = false)
                    }
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (inWeb) {
                    moveCursor(0f, -cursorStep(event))
                    return true
                }
                if (usingExo) {
                    overlay?.isVisible = true
                    cycleQuality()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (inWeb) {
                    moveCursor(0f, cursorStep(event))
                    return true
                }
                if (usingExo) {
                    overlay?.isVisible = true
                    cycleQuality()
                    return true
                }
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (inWeb && !webBackConsumedOverlay) {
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
                if (inWeb) {
                    if ((event?.repeatCount ?: 0) == 0) cycleWebLanguage(audio = false)
                    return true
                }
                if (usingExo) {
                    cycleSubtitleLanguage(); return true
                }
            }
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> {
                if (inWeb) {
                    if ((event?.repeatCount ?: 0) == 0) cycleWebLanguage(audio = true)
                    return true
                }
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
        if (usingExo && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            val repeat = event?.repeatCount ?: 0
            if (repeat > 0) {
                seekBy(if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -seekStepForRepeat(event) else seekStepForRepeat(event))
            } else {
                cycleSubtitleLanguage()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun focusableLabel(initial: String, onActivate: () -> Unit): TextView =
        TextView(this).apply {
            setTextColor(0xFFE50914.toInt())
            textSize = 16f
            setPadding(0, 12, 0, 0)
            text = initial
            isFocusable = true
            isFocusableInTouchMode = true
            setOnClickListener { onActivate() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_UP &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
                ) {
                    onActivate(); true
                } else false
            }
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

    private fun modeLabel(mode: String) = when (mode) {
        MODE_EXO -> "Native ExoPlayer (experimental)"
        MODE_AUTO -> "Auto (web like desktop; HiAnime may be native)"
        else -> "Web player (like desktop Streambert)"
    }

    private fun scorePlaylist(url: String): Int {
        val u = url.lowercase()
        var score = 0
        if (u.contains("m3u8")) score += 50
        if (u.contains("master")) score += 40
        if (u.contains("index")) score += 20
        if (u.contains("playlist")) score += 15
        if (u.contains("manifest")) score += 25
        if (u.contains(".mp4")) score += 30
        if (u.contains("audio") && !u.contains("video")) score -= 40
        if (u.contains("subtitle") || u.contains(".vtt")) score -= 100
        return score
    }

    private fun looksLikePlaylist(url: String): Boolean {
        val u = url.lowercase()
        return u.contains(".m3u8") || u.contains("m3u8?") || u.contains("/manifest") || u.contains("format=m3u8")
    }

    private fun looksLikeMp4(url: String): Boolean {
        val u = url.lowercase()
        return u.contains(".mp4") && !u.contains(".m3u8")
    }

    private fun looksLikeSubtitle(url: String): Boolean {
        val u = url.lowercase()
        return u.contains(".vtt") || u.contains("format=vtt") || u.contains(".srt") ||
            (u.contains("subtitle") && (u.contains("vtt") || u.contains("srt")))
    }

    private fun guessLang(url: String): String {
        val u = url.lowercase()
        Regex("""(?:lang|language|locale)[=_-]([a-z]{2})""").find(u)?.let { return it.groupValues[1] }
        for (code in listOf("en", "es", "fr", "de", "pt", "it", "ja", "ko", "zh")) {
            if (Regex("""(?:^|[^\w])$code(?:[^\w]|$)""").containsMatchIn(u)) return code
        }
        return preferredSubLang
    }

    private fun mimeForSubtitle(url: String): String {
        val u = url.lowercase()
        return when {
            u.contains(".srt") -> MimeTypes.APPLICATION_SUBRIP
            u.contains("ass") || u.contains("ssa") -> MimeTypes.TEXT_SSA
            else -> MimeTypes.TEXT_VTT
        }
    }

    private fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull() ?: url.take(40)

    private fun releasePlayer() {
        playerView?.player = null
        player?.release()
        player = null
    }

    override fun onStop() {
        player?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(sniffTimeout)
        mainHandler.removeCallbacks(pickBestRunnable)
        mainHandler.removeCallbacks(muteWebMediaRunnable)
        mainHandler.removeCallbacks(tryPlayRunnable)
        mainHandler.removeCallbacks(dismissGateRunnable)
        mainHandler.removeCallbacks(hideCursorRunnable)
        mainHandler.removeCallbacks(refreshDebugRunnable)
        PlayerLog.i("destroy")
        releasePlayer()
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
        const val EXTRA_QUALITY = "quality"
        const val EXTRA_IS_ANIME = "isAnime"
        const val EXTRA_EPISODE = "episode"
        const val EXTRA_ANIME_AUDIO = "animeAudio"
        const val EXTRA_SUBTITLE_LANG = "subtitleLang"
        const val EXTRA_PLAYER_MODE = "playerMode"
        const val EXTRA_PLAYER_DEBUG = "playerDebug"

        const val MODE_AUTO = "auto"
        const val MODE_EXO = "exo"
        const val MODE_WEB = "web"

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
}
