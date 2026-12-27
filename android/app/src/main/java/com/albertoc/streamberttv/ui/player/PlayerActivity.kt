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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.albertoc.streamberttv.StreambertApp
import com.albertoc.streamberttv.data.model.HistoryEntry
import com.albertoc.streamberttv.data.model.SavedPosition
import com.albertoc.streamberttv.data.source.AniSkip
import com.albertoc.streamberttv.data.source.HiAnime
import com.albertoc.streamberttv.data.source.PlayerSources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** Plays a provider embed in a hardened WebView with app-drawn controls driven by the TV remote. */
class PlayerActivity : ComponentActivity() {
    private enum class Mode { Playing, Controls, Menu, Cursor }

    private data class NextEpisode(val season: Int, val episode: Int, val name: String?)

    private data class ControlButton(val id: String, val label: String, val action: () -> Unit)

    private val handler = Handler(Looper.getMainLooper())
    private val settings get() = StreambertApp.instance.settings
    private val tmdb get() = StreambertApp.instance.tmdb

    private lateinit var request: PlaybackRequest
    private lateinit var rootLayout: FrameLayout
    private lateinit var webView: WebView
    private lateinit var bridge: VideoBridge
    private lateinit var controls: PlayerControlsView
    private lateinit var cursorView: VirtualCursorView
    private lateinit var hiAnimePlayer: HiAnimeLocalPlayer
    private var resolveJob: Job? = null
    private var intro: AniSkip.Interval? = null
    private var debugView: TextView? = null
    private var debugScroll: ScrollView? = null

    private var embedUrl = ""
    private var mode = Mode.Playing
    private var video: VideoState? = null
    private var resumeTarget: Double? = null
    private var nextEpisode: NextEpisode? = null

    private var controlsRow = 0
    private var focusedButtonId: String? = null
    private var menuShowsTracks = false

    private var optimisticPosition: Double? = null
    private var optimisticUntil = 0L
    private var lastSeekAt = 0L
    private var lastSavedAt = 0L
    private var backArmedUntil = 0L

    private var countdownLeft = 0
    private var countdownDismissed = false

    private var cursorX = 0f
    private var cursorY = 0f

    private val hidePanelRunnable = Runnable { if (mode == Mode.Playing && video?.paused != true) controls.hidePanel() }
    private val controlsIdleRunnable = Runnable {
        if (mode == Mode.Controls && video?.paused != true) {
            mode = Mode.Playing
            controls.hidePanel()
        }
    }
    private val tracksTimeoutRunnable = Runnable { if (mode == Mode.Menu && menuShowsTracks) showTracksMenu(null) }
    private val countdownRunnable = object : Runnable {
        override fun run() {
            if (countdownLeft <= 0) return
            countdownLeft--
            if (countdownLeft == 0) playNextEpisode() else {
                renderCountdown()
                handler.postDelayed(this, 1_000)
            }
        }
    }
    private val dismissGateRunnable = object : Runnable {
        override fun run() {
            webView.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
            handler.postDelayed(this, 800)
        }
    }
    private val refreshDebugRunnable = object : Runnable {
        override fun run() {
            debugView?.text = PlayerLog.snapshot(50)
            debugScroll?.fullScroll(ScrollView.FOCUS_DOWN)
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val parsed = PlaybackRequest.fromIntent(intent)
        if (parsed == null) {
            Toast.makeText(this, "Missing title to play", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        request = parsed

        PlayerLog.configure(this, request.debug)
        if (request.debug) PlayerLog.clear()
        PlayerLog.i("start title=${request.title} source=${request.sourceId} key=${request.progressKey}")

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        setContentView(rootLayout)

        hiAnimePlayer = HiAnimeLocalPlayer(this)
        webView = buildWebView()
        rootLayout.addView(webView, matchParent())

        bridge = VideoBridge(webView, ::onVideoState, ::onTracks)
        bridge.install()

        controls = PlayerControlsView(this)
        rootLayout.addView(controls, matchParent())

        cursorView = VirtualCursorView(this).apply {
            isVisible = false
            elevation = 64f
        }
        rootLayout.addView(cursorView, FrameLayout.LayoutParams(dp(40), dp(40)))

        if (request.debug) addDebugPanel()
        rootLayout.requestFocus()

        if (!bridge.supported) {
            controls.showHint("This TV's WebView is too old for app controls. Use the Cursor button.", 6_000)
        }

        load(request, startAt = null)
        lifecycleScope.launch {
            val saved = settings.getPosition(request.progressKey) ?: return@launch
            if (video.let { it == null || it.position < 5 } && resumeTarget == null) resumeTarget = saved.positionSec
        }
        controls.showHint("OK play/pause  ·  ← → seek  ·  ↑ controls  ·  ↓ subtitles & audio", 6_000)
    }

    /** @param manual the user picked this source, so a remembered HiAnime fallback is not applied. */
    private fun load(newRequest: PlaybackRequest, startAt: Double?, manual: Boolean = false) {
        request = newRequest
        resolveJob?.cancel()
        hiAnimePlayer.clear()
        intro = null
        bridge.prepareForLoad()
        video = null
        optimisticPosition = null
        resumeTarget = startAt
        cancelCountdown(dismiss = false)
        countdownDismissed = false
        controls.setTitle(request.title, request.episodeLabel)
        controls.setProgress(0.0, 0.0)
        if (PlayerSources.byId(request.sourceId).async) {
            embedUrl = ""
            webView.loadUrl("about:blank")
            resolveHiAnime(request, manual)
        } else {
            embedUrl = request.embedUrl()
            PlayerLog.i("load url=${embedUrl.take(140)}")
            webView.loadUrl(embedUrl)
        }

        handler.removeCallbacks(dismissGateRunnable)
        handler.post(dismissGateRunnable)
        handler.postDelayed({ handler.removeCallbacks(dismissGateRunnable) }, 45_000)

        nextEpisode = null
        loadNextEpisode()
    }

    // region HiAnime

    private fun failoverKey(target: PlaybackRequest) = "${target.progressKey}_${target.animeAudio}"

    private fun resolveHiAnime(target: PlaybackRequest, manual: Boolean) {
        val key = failoverKey(target)
        resolveJob = lifecycleScope.launch {
            if (!manual) {
                val remembered = settings.getFailoverSource(key)
                if (remembered != null && remembered != target.sourceId && request === target) {
                    failOver(target, remembered, "Not on HiAnime")
                    return@launch
                }
            }
            controls.showHint("HiAnime · searching…", 20_000)
            val stream = try {
                withContext(Dispatchers.IO) {
                    HiAnime.resolve(
                        title = target.title,
                        isMovie = !target.isEpisode,
                        seasonNumber = target.season ?: 1,
                        episodeNumber = target.episode ?: 1,
                        mode = target.animeAudio,
                    ) { stage ->
                        val label = when (stage) {
                            HiAnime.Stage.Search -> "HiAnime · searching…"
                            HiAnime.Stage.Episodes -> "HiAnime · loading episodes…"
                            HiAnime.Stage.Stream -> "HiAnime · getting the stream…"
                        }
                        handler.post { if (request === target) controls.showHint(label, 20_000) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (request !== target) return@launch
                PlayerLog.w("hianime failed: ${e.message}")
                val next = PlayerSources.nextNonAsync(target.sourceId)
                if (next == null) {
                    controls.showHint("HiAnime: ${e.message}", 6_000)
                    return@launch
                }
                settings.setFailoverSource(key, next)
                failOver(target, next, "Not found on HiAnime")
                return@launch
            }
            if (request !== target) return@launch
            settings.clearFailoverSource(key)
            PlayerLog.i("hianime matched=${stream.matchedTitle} ep=${stream.episodeNumber} mal=${stream.malId}")
            hiAnimePlayer.set(stream)
            embedUrl = hiAnimePlayer.pageUrl()
            webView.loadUrl(embedUrl)
            controls.showHint("HiAnime · ${stream.matchedTitle}", 3_000)
            stream.malId?.let { mal ->
                val found = AniSkip.intro(mal, stream.episodeNumber)
                if (request === target) intro = found
            }
        }
    }

    private fun failOver(target: PlaybackRequest, sourceId: String, reason: String) {
        val next = target.withSource(sourceId)
        PlayerLog.i("failover ${target.sourceId} -> ${next.sourceId}")
        load(next, startAt = resumeTarget)
        controls.showHint("$reason · playing on ${PlayerSources.byId(next.sourceId).label}", 5_000)
    }

    // endregion

    // region Video state

    private fun onVideoState(state: VideoState) {
        video = state
        resumeTarget?.let { target ->
            if (state.duration <= 0) return@let
            resumeTarget = null
            if (target > 30 && target < state.duration - 120) {
                bridge.seekTo(target)
                optimisticPosition = target
                optimisticUntil = SystemClock.uptimeMillis() + 2_000
                controls.showHint("Resumed at ${PlayerControlsView.formatTime(target)}  ·  Start over is in ↑ controls", 5_000)
                PlayerLog.i("resume at=$target")
            }
        }
        updateProgress()
        savePosition(force = false)

        val next = nextEpisode
        if (next != null && !countdownDismissed && countdownLeft == 0 && state.duration > 0 &&
            (state.ended || state.duration - state.position <= 30)
        ) {
            startCountdown()
        }
        if (state.ended && next == null && mode == Mode.Playing) showPeek(sticky = true)
        if (mode == Mode.Controls) refreshControls()
    }

    private fun displayedPosition(): Double {
        val opt = optimisticPosition
        if (opt != null && SystemClock.uptimeMillis() < optimisticUntil) return opt
        optimisticPosition = null
        return video?.position ?: 0.0
    }

    private fun updateProgress() {
        controls.setProgress(displayedPosition(), video?.duration ?: 0.0)
    }

    private fun savePosition(force: Boolean) {
        val state = video ?: return
        if (state.duration <= 0) return
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastSavedAt < 10_000) return
        lastSavedAt = now
        val key = request.progressKey
        val pos = state.position
        val dur = state.duration
        saveScope.launch {
            when {
                pos > dur * 0.95 -> settings.clearPosition(key)
                pos > 30 -> settings.setPosition(key, SavedPosition(pos, dur, System.currentTimeMillis()))
            }
        }
    }

    // endregion

    // region Playback actions

    private fun togglePlay() {
        if (!bridge.hasVideo) {
            controls.showHint("Starting video…")
            webView.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
            clickAt(rootLayout.width / 2f, rootLayout.height / 2f)
            return
        }
        val wasPaused = video?.paused ?: true
        bridge.togglePlay()
        controls.flashCenter(if (wasPaused) "▶" else "❚❚")
        if (wasPaused) {
            if (mode == Mode.Playing) controls.hidePanel()
        } else if (mode == Mode.Playing) {
            showPeek(sticky = true)
        }
    }

    private fun seek(direction: Int, repeat: Int) {
        val now = SystemClock.uptimeMillis()
        if (repeat > 0 && now - lastSeekAt < 280) return
        lastSeekAt = now
        val step = when {
            repeat >= 20 -> 30
            repeat >= 8 -> 20
            else -> 10
        } * direction
        jumpTo(displayedPosition() + step, if (direction > 0) "$step s »" else "« ${-step} s")
    }

    private fun skipIntro() {
        val position = displayedPosition()
        val op = intro
        if (op != null && position >= op.start - 10 && position < op.end - 1) {
            jumpTo(op.end, "Intro skipped »")
        } else {
            jumpTo(position + 85, "+85 s »")
        }
    }

    private fun startOver() = jumpTo(0.0, "⏮")

    private fun jumpTo(seconds: Double, label: String) {
        if (!bridge.hasVideo) {
            controls.showHint("Seeking works once the video is playing")
            return
        }
        val duration = video?.duration ?: 0.0
        var target = seconds
        if (duration > 0) target = target.coerceAtMost(duration - 1)
        target = target.coerceAtLeast(0.0)
        bridge.seekTo(target)
        optimisticPosition = target
        optimisticUntil = SystemClock.uptimeMillis() + 1_500
        updateProgress()
        controls.flashCenter(label)
        if (mode == Mode.Playing) showPeek(sticky = false)
    }

    private fun showPeek(sticky: Boolean) {
        controls.showPanel(seekFocused = false, buttons = emptyList(), focusedButton = -1)
        handler.removeCallbacks(hidePanelRunnable)
        if (!sticky) handler.postDelayed(hidePanelRunnable, 3_000)
    }

    // endregion

    // region Controls row

    private fun controlButtons(): List<ControlButton> {
        val state = video
        val position = displayedPosition()
        return buildList {
            add(ControlButton("play", if (state?.paused == false) "Pause" else "Play") { togglePlay() })
            add(ControlButton("tracks", "Subtitles & audio") { openTracksMenu() })
            if (state == null || position < 900) add(ControlButton("intro", "Skip intro") { skipIntro() })
            if (position > 60) add(ControlButton("restart", "Start over") { startOver() })
            if (nextEpisode != null) add(ControlButton("next", "Next episode") { playNextEpisode() })
            add(ControlButton("source", "Source: ${PlayerSources.byId(request.sourceId).label}") { openSourceMenu() })
            add(ControlButton("cursor", "Cursor") { enterCursorMode() })
        }
    }

    private fun openControls() {
        mode = Mode.Controls
        controlsRow = 0
        handler.removeCallbacks(hidePanelRunnable)
        refreshControls()
    }

    private fun refreshControls() {
        val buttons = controlButtons()
        val index = buttons.indexOfFirst { it.id == focusedButtonId }.takeIf { it >= 0 } ?: 0
        focusedButtonId = buttons.getOrNull(index)?.id
        controls.showPanel(
            seekFocused = controlsRow == 0,
            buttons = buttons.map { it.label },
            focusedButton = if (controlsRow == 1) index else -1,
        )
        handler.removeCallbacks(controlsIdleRunnable)
        handler.postDelayed(controlsIdleRunnable, 7_000)
    }

    private fun moveButtonFocus(delta: Int) {
        val buttons = controlButtons()
        val index = buttons.indexOfFirst { it.id == focusedButtonId }.takeIf { it >= 0 } ?: 0
        focusedButtonId = buttons[(index + delta).coerceIn(0, buttons.lastIndex)].id
        refreshControls()
    }

    private fun activateFocusedButton() {
        val button = controlButtons().firstOrNull { it.id == focusedButtonId } ?: return
        if (button.id != "play") closeControls()
        button.action()
        if (mode == Mode.Controls) refreshControls()
    }

    private fun closeControls() {
        handler.removeCallbacks(controlsIdleRunnable)
        mode = Mode.Playing
        if (video?.paused == true) showPeek(sticky = true) else controls.hidePanel()
    }

    // endregion

    // region Menus

    private fun openTracksMenu() {
        mode = Mode.Menu
        menuShowsTracks = true
        controls.hidePanel()
        if (!bridge.hasVideo) {
            showTracksMenu(null)
            return
        }
        controls.showMenu("Subtitles & audio", listOf(MenuEntry("Looking for tracks…", MenuEntry.Kind.Info)))
        bridge.requestTracks()
        handler.removeCallbacks(tracksTimeoutRunnable)
        handler.postDelayed(tracksTimeoutRunnable, 1_500)
    }

    private fun onTracks(tracks: TrackList) {
        PlayerLog.i("tracks subs=${tracks.subtitles.size} audio=${tracks.audio.size}")
        if (mode != Mode.Menu || !menuShowsTracks) return
        handler.removeCallbacks(tracksTimeoutRunnable)
        showTracksMenu(tracks)
    }

    private fun showTracksMenu(tracks: TrackList?) {
        val entries = mutableListOf<MenuEntry>()
        if (tracks == null) {
            entries += MenuEntry(
                if (bridge.hasVideo) "This player didn't share its tracks with the app." else "No video is playing yet.",
                MenuEntry.Kind.Info,
            )
        } else {
            entries += MenuEntry("Subtitles", MenuEntry.Kind.Header)
            if (tracks.subtitles.isEmpty()) {
                entries += MenuEntry("None found in this player", MenuEntry.Kind.Info)
            } else {
                entries += MenuEntry("Off", checked = tracks.subtitles.none { it.selected }) {
                    bridge.selectSubtitle("off")
                    controls.showHint("Subtitles off")
                }
                tracks.subtitles.forEach { t ->
                    entries += MenuEntry(t.label, checked = t.selected) {
                        bridge.selectSubtitle(t.id)
                        controls.showHint("Subtitles: ${t.label}")
                    }
                }
            }
            entries += MenuEntry("Audio", MenuEntry.Kind.Header)
            if (tracks.audio.isEmpty()) {
                entries += MenuEntry("Only the default audio track", MenuEntry.Kind.Info)
            } else {
                tracks.audio.forEach { t ->
                    entries += MenuEntry(t.label, checked = t.selected) {
                        bridge.selectAudio(t.id)
                        controls.showHint("Audio: ${t.label}")
                    }
                }
            }
        }
        entries += MenuEntry("More", MenuEntry.Kind.Header)
        entries += MenuEntry("Open the provider's own menu with the cursor") { enterCursorMode() }
        entries += MenuEntry("Try another source") { openSourceMenu() }
        controls.showMenu("Subtitles & audio", entries)
    }

    private fun openSourceMenu() {
        mode = Mode.Menu
        menuShowsTracks = false
        controls.hidePanel()
        val entries = PlayerSources.all.filter { request.isAnime || !it.animeOnly }.map { src ->
            val label = src.label + (src.note?.let { " · $it" } ?: "")
            MenuEntry(label, checked = src.id == request.sourceId) { switchSource(src.id) }
        }
        controls.showMenu("Source", entries)
    }

    private fun closeMenu() {
        handler.removeCallbacks(tracksTimeoutRunnable)
        controls.hideMenu()
        mode = Mode.Playing
        if (video?.paused == true) showPeek(sticky = true)
    }

    private fun switchSource(id: String) {
        if (id == request.sourceId) return
        savePosition(force = true)
        val keepAt = displayedPosition().takeIf { it > 5 } ?: resumeTarget
        val next = request.withSource(id)
        lifecycleScope.launch { settings.setPlayerSource(next.sourceId) }
        controls.showHint("Switching to ${PlayerSources.byId(next.sourceId).label}…")
        PlayerLog.i("switch-source ${request.sourceId} -> ${next.sourceId} at=$keepAt")
        load(next, startAt = keepAt, manual = true)
    }

    // endregion

    // region Next episode

    private fun loadNextEpisode() {
        if (!request.isEpisode) return
        val current = request
        lifecycleScope.launch {
            val found = runCatching { findNextEpisode(current) }
                .onFailure { PlayerLog.w("next-episode lookup failed: ${it.message}") }
                .getOrNull()
            if (request.progressKey == current.progressKey) {
                nextEpisode = found
                PlayerLog.i("next-episode $found")
                if (mode == Mode.Controls) refreshControls()
            }
        }
    }

    private suspend fun findNextEpisode(current: PlaybackRequest): NextEpisode? {
        val season = current.season ?: return null
        val episode = current.episode ?: return null
        val sameSeason = tmdb.season(current.tmdbId, season).episodes
            .filter { it.episodeNumber > episode }
            .minByOrNull { it.episodeNumber }
        if (sameSeason != null) return NextEpisode(season, sameSeason.episodeNumber, sameSeason.name)
        val nextSeason = tmdb.tv(current.tmdbId).seasons
            .filter { it.seasonNumber > season && (it.episodeCount ?: 0) > 0 }
            .minByOrNull { it.seasonNumber } ?: return null
        val first = tmdb.season(current.tmdbId, nextSeason.seasonNumber).episodes.minByOrNull { it.episodeNumber }
        return NextEpisode(nextSeason.seasonNumber, first?.episodeNumber ?: 1, first?.name)
    }

    private fun startCountdown() {
        countdownLeft = 10
        renderCountdown()
        handler.removeCallbacks(countdownRunnable)
        handler.postDelayed(countdownRunnable, 1_000)
    }

    private fun renderCountdown() {
        val next = nextEpisode ?: return
        val name = next.name?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        controls.showCountdown("Next episode in $countdownLeft s\nS${next.season} · E${next.episode}$name\nOK  play now    Back  cancel")
    }

    private fun cancelCountdown(dismiss: Boolean) {
        handler.removeCallbacks(countdownRunnable)
        countdownLeft = 0
        if (dismiss) countdownDismissed = true
        controls.hideCountdown()
    }

    private fun playNextEpisode() {
        val next = nextEpisode ?: return
        cancelCountdown(dismiss = false)
        savePosition(force = true)
        val upcoming = request.copy(
            season = next.season,
            episode = next.episode,
            episodeName = next.name,
            preferAnime = request.preferAnime && next.season == request.season,
        )
        lifecycleScope.launch {
            settings.addHistory(
                HistoryEntry(
                    id = upcoming.tmdbId,
                    mediaType = upcoming.mediaType,
                    title = upcoming.title,
                    posterPath = upcoming.posterPath,
                    watchedAt = System.currentTimeMillis(),
                    season = upcoming.season,
                    episode = upcoming.episode,
                    episodeName = upcoming.episodeName,
                ),
            )
        }
        if (mode != Mode.Playing) {
            controls.hideMenu()
            mode = Mode.Playing
        }
        controls.hidePanel()
        controls.showHint("Playing ${upcoming.episodeLabel}")
        PlayerLog.i("next-episode play ${upcoming.progressKey}")
        load(upcoming, startAt = null)
    }

    // endregion

    // region Cursor

    private fun enterCursorMode() {
        controls.hideMenu()
        controls.hidePanel()
        mode = Mode.Cursor
        if (cursorX == 0f && cursorY == 0f) {
            cursorX = rootLayout.width / 2f
            cursorY = rootLayout.height / 2f
        }
        cursorView.isVisible = true
        positionCursor()
        controls.showHint("Cursor  ·  D-pad moves  ·  OK clicks  ·  Back returns to the app controls", 5_000)
    }

    private fun exitCursorMode() {
        cursorView.isVisible = false
        mode = Mode.Playing
    }

    private fun positionCursor() {
        val size = cursorView.width.takeIf { it > 0 } ?: dp(40)
        cursorX = cursorX.coerceIn(0f, max(0f, rootLayout.width - 1f))
        cursorY = cursorY.coerceIn(0f, max(0f, rootLayout.height - 1f))
        cursorView.x = min(max(0f, (rootLayout.width - size).toFloat()), cursorX)
        cursorView.y = min(max(0f, (rootLayout.height - size).toFloat()), cursorY)
        cursorView.bringToFront()
    }

    private fun cursorStep(repeat: Int): Float {
        val base = 18f * resources.displayMetrics.density
        return when {
            repeat > 20 -> base * 4.5f
            repeat > 10 -> base * 3f
            repeat > 4 -> base * 2f
            else -> base
        }
    }

    /** Taps the WebView after disarming invisible ad layers, so the tap reaches the real control. */
    private fun clickAt(x: Float, y: Float) {
        val rootLoc = IntArray(2)
        val webLoc = IntArray(2)
        rootLayout.getLocationOnScreen(rootLoc)
        webView.getLocationOnScreen(webLoc)
        val xInWeb = x + rootLoc[0] - webLoc[0]
        val yInWeb = y + rootLoc[1] - webLoc[1]
        PlayerLog.i("click x=${x.toInt()} y=${y.toInt()}")
        webView.evaluateJavascript(WebPlayerHardening.disarmOverlaysScript()) {
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, xInWeb, yInWeb, 0)
            val up = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, xInWeb, yInWeb, 0)
            try {
                webView.dispatchTouchEvent(down)
                webView.dispatchTouchEvent(up)
            } catch (t: Throwable) {
                PlayerLog.w("click-fail ${t.message}")
            } finally {
                down.recycle()
                up.recycle()
            }
            handler.postDelayed({ webView.evaluateJavascript(WebPlayerHardening.rearmOverlaysScript(), null) }, 600)
        }
    }

    // endregion

    // region Keys

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode !in handledKeys) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) onRemoteKey(event.keyCode, event.repeatCount)
        return true
    }

    private fun onRemoteKey(code: Int, repeat: Int) {
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (repeat == 0) togglePlay()
                return
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> return seek(-1, repeat)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> return seek(1, repeat)
            KeyEvent.KEYCODE_CAPTIONS -> {
                if (repeat == 0) openTracksMenu()
                return
            }
        }
        val key = when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Key.Ok
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> Key.Back
            KeyEvent.KEYCODE_DPAD_LEFT -> Key.Left
            KeyEvent.KEYCODE_DPAD_RIGHT -> Key.Right
            KeyEvent.KEYCODE_DPAD_UP -> Key.Up
            KeyEvent.KEYCODE_DPAD_DOWN -> Key.Down
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> Key.Up
            else -> return
        }
        when (mode) {
            Mode.Playing -> onPlayingKey(key, repeat)
            Mode.Controls -> onControlsKey(key, repeat)
            Mode.Menu -> onMenuKey(key, repeat)
            Mode.Cursor -> onCursorKey(key, repeat)
        }
    }

    private enum class Key { Ok, Back, Left, Right, Up, Down }

    private fun onPlayingKey(key: Key, repeat: Int) {
        when (key) {
            Key.Ok -> if (repeat == 0) {
                if (countdownLeft > 0) playNextEpisode() else togglePlay()
            }
            Key.Left -> seek(-1, repeat)
            Key.Right -> seek(1, repeat)
            Key.Up -> if (repeat == 0) openControls()
            Key.Down -> if (repeat == 0) openTracksMenu()
            Key.Back -> if (repeat == 0) {
                when {
                    countdownLeft > 0 -> cancelCountdown(dismiss = true)
                    SystemClock.uptimeMillis() < backArmedUntil -> finish()
                    else -> {
                        backArmedUntil = SystemClock.uptimeMillis() + 2_500
                        webView.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                        controls.showHint("Press Back again to exit", 2_500)
                    }
                }
            }
        }
    }

    private fun onControlsKey(key: Key, repeat: Int) {
        handler.removeCallbacks(controlsIdleRunnable)
        handler.postDelayed(controlsIdleRunnable, 7_000)
        when (key) {
            Key.Back -> if (repeat == 0) closeControls()
            Key.Up -> if (repeat == 0 && controlsRow == 1) {
                controlsRow = 0
                refreshControls()
            }
            Key.Down -> if (repeat == 0) {
                if (controlsRow == 0) {
                    controlsRow = 1
                    refreshControls()
                } else {
                    closeControls()
                }
            }
            Key.Left -> if (controlsRow == 0) seek(-1, repeat) else if (repeat == 0) moveButtonFocus(-1)
            Key.Right -> if (controlsRow == 0) seek(1, repeat) else if (repeat == 0) moveButtonFocus(1)
            Key.Ok -> if (repeat == 0) {
                if (controlsRow == 0) {
                    togglePlay()
                    refreshControls()
                } else {
                    activateFocusedButton()
                }
            }
        }
    }

    private fun onMenuKey(key: Key, repeat: Int) {
        when (key) {
            Key.Up -> controls.moveMenu(-1)
            Key.Down -> controls.moveMenu(1)
            Key.Back, Key.Left -> if (repeat == 0) closeMenu()
            Key.Right -> Unit
            Key.Ok -> if (repeat == 0) {
                val action = controls.selectedMenuAction() ?: return
                closeMenu()
                action()
            }
        }
    }

    private fun onCursorKey(key: Key, repeat: Int) {
        val step = cursorStep(repeat)
        when (key) {
            Key.Left -> cursorX -= step
            Key.Right -> cursorX += step
            Key.Up -> cursorY -= step
            Key.Down -> cursorY += step
            Key.Ok -> if (repeat == 0) {
                val tip = 4f * resources.displayMetrics.density
                clickAt(cursorX + tip, cursorY + tip)
                cursorView.flash()
            }
            Key.Back -> if (repeat == 0) {
                exitCursorMode()
                openControls()
                return
            }
        }
        positionCursor()
    }

    // endregion

    // region WebView

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(): WebView =
        WebView(this).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.userAgentString = USER_AGENT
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
                    if (grant.isNotEmpty()) request.grant(grant) else request.deny()
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: android.webkit.GeolocationPermissions.Callback?,
                ) {
                    callback?.invoke(origin, false, false)
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val allow = WebPlayerHardening.shouldAllowNavigation(request, embedUrl)
                    if (!allow) PlayerLog.w("nav-blocked main=${request?.isForMainFrame} ${request?.url}")
                    return !allow
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): android.webkit.WebResourceResponse? {
                    if (request != null) hiAnimePlayer.intercept(request)?.let { return it }
                    val url = request?.url?.toString().orEmpty()
                    if (url.isNotBlank() && WebPlayerHardening.isBlocked(url)) {
                        PlayerLog.i("ad-blocked ${hostOf(url)}")
                        return WebPlayerHardening.blockedResponse()
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    view?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    PlayerLog.i("page-finished ${url?.take(120)}")
                    val page = url ?: embedUrl
                    if (embedUrl.isNotBlank() && !WebPlayerHardening.isAllowedPlayerPage(page, embedUrl)) {
                        PlayerLog.w("escaped-embed-reload from=${page.take(120)}")
                        view?.loadUrl(embedUrl)
                        return
                    }
                    view?.evaluateJavascript(WebPlayerHardening.injectScript(page), null)
                    view?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                    view?.evaluateJavascript(WebPlayerHardening.tryPlayScript(), null)
                    handler.postDelayed({
                        view?.evaluateJavascript(WebPlayerHardening.injectScript(page), null)
                        view?.evaluateJavascript(WebPlayerHardening.dismissInterstitialScript(), null)
                    }, 1200)
                }
            }
        }

    private fun addDebugPanel() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0x99000000.toInt())
            isFocusable = false
        }
        val text = TextView(this).apply {
            setTextColor(0xFFB6F3C2.toInt())
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(24, 16, 24, 16)
        }
        scroll.addView(text)
        rootLayout.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 240, Gravity.TOP))
        debugScroll = scroll
        debugView = text
        handler.post(refreshDebugRunnable)
    }

    // endregion

    override fun onStart() {
        super.onStart()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onStop() {
        if (::webView.isInitialized) {
            savePosition(force = true)
            bridge.pause()
            webView.onPause()
        }
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        PlayerLog.i("destroy")
        if (::webView.isInitialized) {
            webView.loadUrl("about:blank")
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun matchParent() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun hostOf(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: url.take(40)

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
            fill.color = if (SystemClock.uptimeMillis() < flashUntil) Color.WHITE else 0xFFE50914.toInt()
            canvas.drawPath(path, fill)
            canvas.drawPath(path, stroke)
        }
    }

    companion object {
        private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private val handledKeys = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_CAPTIONS,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        )

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
}
