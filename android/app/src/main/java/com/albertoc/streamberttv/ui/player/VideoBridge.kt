package com.albertoc.streamberttv.ui.player

import android.os.SystemClock
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

data class VideoState(
    val position: Double,
    val duration: Double,
    val paused: Boolean,
    val ended: Boolean,
)

data class TrackOption(val id: String, val label: String, val selected: Boolean)

data class TrackList(val subtitles: List<TrackOption>, val audio: List<TrackOption>)

/**
 * Drives the provider's real `<video>` element from the app.
 *
 * Provider embeds nest the video in cross-origin iframes, which `evaluateJavascript` can't reach.
 * A document-start script runs in every frame instead; each frame that has a video reports its
 * state once a second, and commands go back to whichever frame holds the main video.
 */
class VideoBridge(
    private val webView: WebView,
    private val onState: (VideoState) -> Unit,
    private val onTracks: (TrackList) -> Unit,
) {
    private class Frame(val proxy: JavaScriptReplyProxy, var state: VideoState, var area: Double, var lastSeen: Long)

    private val frames = HashMap<String, Frame>()
    private var generation = 0
    private var script: ScriptHandler? = null

    val supported: Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    val hasVideo: Boolean get() = activeFrame() != null

    fun install() {
        if (!supported) {
            PlayerLog.w("bridge-unsupported")
            return
        }
        WebViewCompat.addWebMessageListener(webView, OBJECT_NAME, setOf("*")) { _, message, _, _, proxy ->
            handle(message.data ?: return@addWebMessageListener, proxy)
        }
    }

    /**
     * Call before every `loadUrl`. The old page keeps reporting until it unloads, so each load gets a new
     * generation and reports from earlier ones are dropped.
     */
    fun prepareForLoad() {
        frames.clear()
        if (!supported) return
        generation++
        script?.remove()
        script = WebViewCompat.addDocumentStartJavaScript(webView, bridgeScript(generation), setOf("*"))
    }

    fun togglePlay() = send(JSONObject().put("cmd", "toggle"))
    fun play() = send(JSONObject().put("cmd", "play"))
    fun pause() = send(JSONObject().put("cmd", "pause"))
    fun seekBy(seconds: Double) = send(JSONObject().put("cmd", "seekBy").put("value", seconds))
    fun seekTo(seconds: Double) = send(JSONObject().put("cmd", "seekTo").put("value", seconds))
    fun requestTracks() = send(JSONObject().put("cmd", "tracks"))
    fun selectSubtitle(id: String) = send(JSONObject().put("cmd", "setText").put("value", id))
    fun selectAudio(id: String) = send(JSONObject().put("cmd", "setAudio").put("value", id))

    private fun send(command: JSONObject): Boolean {
        val frame = activeFrame() ?: return false
        return runCatching { frame.proxy.postMessage(command.toString()); true }.getOrDefault(false)
    }

    private fun activeFrame(): Frame? {
        val now = SystemClock.uptimeMillis()
        return frames.values
            .filter { now - it.lastSeen < STALE_MS }
            .maxByOrNull { f ->
                (if (!f.state.paused) 4.0 else 0.0) + (if (f.state.duration > 0) 2.0 else 0.0) + f.area / 1e7
            }
    }

    private fun handle(raw: String, proxy: JavaScriptReplyProxy) {
        val msg = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (msg.optInt("gen", -1) != generation) return
        val frameId = msg.optString("frame").ifBlank { return }
        when (msg.optString("type")) {
            "state" -> {
                val state = VideoState(
                    position = msg.optDouble("cur", 0.0),
                    duration = msg.optDouble("dur", 0.0),
                    paused = msg.optBoolean("paused", true),
                    ended = msg.optBoolean("ended", false),
                )
                val frame = frames[frameId]
                if (frame == null) {
                    frames[frameId] = Frame(proxy, state, msg.optDouble("area", 0.0), SystemClock.uptimeMillis())
                } else {
                    frame.state = state
                    frame.area = msg.optDouble("area", 0.0)
                    frame.lastSeen = SystemClock.uptimeMillis()
                }
                if (activeFrame() === frames[frameId]) onState(state)
            }
            "tracks" -> onTracks(TrackList(parseTracks(msg.optJSONArray("text")), parseTracks(msg.optJSONArray("audio"))))
        }
    }

    private fun parseTracks(array: JSONArray?): List<TrackOption> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            TrackOption(o.optString("id"), o.optString("label").ifBlank { "Track ${i + 1}" }, o.optBoolean("on"))
        }
    }

    private companion object {
        const val OBJECT_NAME = "StreambertBridge"
        const val STALE_MS = 3_500L

        fun bridgeScript(generation: Int) = """
            (function(){
              if (window.__sbBridge) return;
              window.__sbBridge = true;
              var B = window.$OBJECT_NAME;
              if (!B) return;
              var gen = $generation;
              var frameId = Math.random().toString(36).slice(2, 10);
              var userPaused = false;
              var autoplayUntil = Date.now() + 30000;
              var lastClick = 0;

              function post(o){ try { o.frame = frameId; o.gen = gen; B.postMessage(JSON.stringify(o)); } catch(e){} }
              function area(v){ var r = v.getBoundingClientRect(); return Math.max(0, r.width) * Math.max(0, r.height); }
              function pick(){
                var best = null, score = -1;
                document.querySelectorAll('video').forEach(function(v){
                  var s = area(v) + (v.duration > 0 ? 1e7 : 0) + (!v.paused ? 1e8 : 0);
                  if (s > score) { score = s; best = v; }
                });
                return best;
              }
              function jw(){
                try { if (typeof window.jwplayer === 'function') { var p = window.jwplayer(); if (p && p.getState) return p; } } catch(e){}
                return null;
              }
              function hls(){
                try {
                  var h = window.hls || (window.player && window.player.hls) || (window.__JW && window.__JW.state && window.__JW.state.hls);
                  if (h && h.levels !== undefined) return h;
                } catch(e){}
                return null;
              }
              function playVideo(v){
                try { v.muted = false; v.volume = 1; var p = v.play(); if (p && p.catch) p.catch(function(){}); } catch(e){}
              }
              function clickPlayButtons(){
                ['.vjs-big-play-button', '.jw-icon-display', '.plyr__control--overlaid', '[class*="big-play"]',
                 'button[aria-label*="Play" i]', 'button[title*="Play" i]', '.play-button', '#play', 'button.play']
                  .forEach(function(sel){
                    document.querySelectorAll(sel).forEach(function(el){
                      try { el.dispatchEvent(new MouseEvent('click', {bubbles:true, cancelable:true, view:window})); } catch(e){}
                    });
                  });
              }
              function state(v){
                var d = v.duration;
                return { type:'state', cur: v.currentTime || 0, dur: (isFinite(d) && d > 0) ? d : 0,
                         paused: !!v.paused, ended: !!v.ended, area: area(v) };
              }
              function tick(){
                var v = pick();
                if (Date.now() < autoplayUntil && !userPaused) {
                  if (v && v.paused && (v.currentTime || 0) < 2) playVideo(v);
                  else if (!v && Date.now() - lastClick > 2500) { lastClick = Date.now(); clickPlayButtons(); }
                }
                if (v) post(state(v));
              }
              function tracks(){
                var v = pick(), p = jw(), h = hls(), text = [], audio = [], i;
                try {
                  if (p && p.getCaptionsList) {
                    var cl = p.getCaptionsList() || [], cc = p.getCurrentCaptions ? p.getCurrentCaptions() : -1;
                    for (i = 1; i < cl.length; i++) text.push({ id:'jw:'+i, label: cl[i].label || cl[i].name || ('Track '+i), on: i === cc });
                  }
                  if (p && p.getAudioTracks) {
                    var al = p.getAudioTracks() || [], ac = p.getCurrentAudioTrack ? p.getCurrentAudioTrack() : -1;
                    for (i = 0; i < al.length; i++) audio.push({ id:'jw:'+i, label: al[i].name || al[i].label || al[i].language || ('Audio '+(i+1)), on: i === ac });
                  }
                } catch(e){}
                try {
                  if (!text.length && h && h.subtitleTracks) h.subtitleTracks.forEach(function(t, i){
                    text.push({ id:'hls:'+i, label: t.name || t.lang || ('Track '+(i+1)), on: i === h.subtitleTrack });
                  });
                  if (!audio.length && h && h.audioTracks) h.audioTracks.forEach(function(t, i){
                    audio.push({ id:'hls:'+i, label: t.name || t.lang || ('Audio '+(i+1)), on: i === h.audioTrack });
                  });
                } catch(e){}
                try {
                  if (!text.length && v && v.textTracks) for (i = 0; i < v.textTracks.length; i++) {
                    var t = v.textTracks[i];
                    if (t.kind === 'subtitles' || t.kind === 'captions') text.push({ id:'h5:'+i, label: t.label || t.language || ('Track '+(i+1)), on: t.mode === 'showing' });
                  }
                  if (!audio.length && v && v.audioTracks) for (i = 0; i < v.audioTracks.length; i++) {
                    var a = v.audioTracks[i];
                    audio.push({ id:'h5:'+i, label: a.label || a.language || ('Audio '+(i+1)), on: !!a.enabled });
                  }
                } catch(e){}
                try {
                  if (!text.length) {
                    var active = window.__JW && window.__JW.SUB ? window.__JW.SUB.activeKey : null;
                    rowMenu().forEach(function(r){
                      var key = r.getAttribute('data-key');
                      if (key === 'off') return;
                      var label = r.querySelector('.jw-row-label');
                      text.push({ id:'row:'+key, label: (label ? label.textContent : r.textContent).trim(), on: key === active });
                    });
                  }
                } catch(e){}
                post({ type:'tracks', text: text, audio: audio });
              }
              // Providers with their own subtitle renderer (vidsrc's "__JW" player) only switch through their menu rows.
              function rowMenu(){
                if (!window.__JW) return [];
                return Array.prototype.slice.call(document.querySelectorAll('.jw-row[data-key]')).filter(function(r){
                  return /^(off|def:|res:|custom)/.test(r.getAttribute('data-key') || '');
                });
              }
              function clickRow(key){
                var row = rowMenu().filter(function(r){ return r.getAttribute('data-key') === key; })[0];
                if (!row) return;
                row.dispatchEvent(new MouseEvent('click', {bubbles:true, cancelable:true, view:window}));
                try { if (window.__JW.closeMenus) window.__JW.closeMenus(); } catch(e){}
              }
              function setText(id){
                var v = pick(), p = jw(), h = hls(), i;
                try {
                  if (id === 'off') {
                    if (p && p.setCurrentCaptions) p.setCurrentCaptions(0);
                    if (h && h.subtitleTracks) h.subtitleTrack = -1;
                    if (v && v.textTracks) for (i = 0; i < v.textTracks.length; i++) v.textTracks[i].mode = 'disabled';
                    clickRow('off');
                    return;
                  }
                  if (id.indexOf('row:') === 0) { clickRow(id.slice(4)); return; }
                  var kind = id.split(':')[0], n = parseInt(id.split(':')[1], 10);
                  if (kind === 'jw' && p) p.setCurrentCaptions(n);
                  if (kind === 'hls' && h) h.subtitleTrack = n;
                  if (kind === 'h5' && v) for (i = 0; i < v.textTracks.length; i++) v.textTracks[i].mode = (i === n ? 'showing' : 'disabled');
                } catch(e){}
              }
              function setAudio(id){
                var v = pick(), p = jw(), h = hls(), i;
                try {
                  var kind = id.split(':')[0], n = parseInt(id.split(':')[1], 10);
                  if (kind === 'jw' && p) p.setCurrentAudioTrack(n);
                  if (kind === 'hls' && h) h.audioTrack = n;
                  if (kind === 'h5' && v) for (i = 0; i < v.audioTracks.length; i++) v.audioTracks[i].enabled = (i === n);
                } catch(e){}
              }
              function seekTo(v, t){
                var d = v.duration;
                t = Math.max(0, t);
                if (isFinite(d) && d > 0) t = Math.min(d - 0.5, t);
                v.currentTime = t;
              }
              B.onmessage = function(ev){
                var m; try { m = JSON.parse(ev.data); } catch(e){ return; }
                var v = pick();
                switch (m.cmd) {
                  case 'toggle':
                    if (!v) { clickPlayButtons(); break; }
                    if (v.paused) { userPaused = false; playVideo(v); } else { userPaused = true; v.pause(); }
                    break;
                  case 'play': userPaused = false; if (v) playVideo(v); else clickPlayButtons(); break;
                  case 'pause': userPaused = true; if (v) v.pause(); break;
                  case 'seekBy': if (v) seekTo(v, (v.currentTime || 0) + m.value); break;
                  case 'seekTo': if (v) seekTo(v, m.value); break;
                  case 'tracks': tracks(); return;
                  case 'setText': setText(m.value); setTimeout(tracks, 300); return;
                  case 'setAudio': setAudio(m.value); setTimeout(tracks, 300); return;
                }
                if (v) setTimeout(function(){ post(state(v)); }, 150);
              };
              setInterval(tick, 1000);
            })();
        """.trimIndent()
    }
}
