package com.albertoc.streamberttv.ui.player

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * Mirrors desktop Streambert's player webview approach:
 * - block ad/tracker hosts (subset of index.js BLOCKED_HOSTS)
 * - inject per-site CSS (from src/ipc/siteTweaks.js) + a generic
 *   "show only video/iframe" rule so provider chrome is minimized
 * - dismiss fake age-gates / "PERMITIR" notification interstitial pages
 */
object WebPlayerHardening {
    private val blockedHostFragments = listOf(
        "doubleclick.net",
        "googlesyndication",
        "google-analytics",
        "googletagmanager",
        "googletagservices",
        "adservice.google",
        "scorecardresearch",
        "facebook.net",
        "hotjar",
        "histats",
        "cloudflareinsights",
        "adsco.re",
        "adx1.com",
        "connatix",
        "imasdk.googleapis",
        "ads-twitter",
        "profitableratecpm",
        "popads",
        "popcash",
        "propellerads",
        "exoclick",
        "juicyads",
        "openfpcdn",
        "usrpubtrk",
        "adexchangeclear",
        "gamesrevenue",
        "outbrain",
        "taboola",
        "mgid",
        "popunder",
        "clickadu",
        "moatads",
        "amazon-adsystem",
        "yandex",
        "rtmark.net",
        "acscdn.com",
        "jwpltx.com",
        "intelligenceadx",
        "preferencenail",
        "protrafficinspector",
        "cloudnestra",
        "neonhorizon",
        "soakysecrets",
        "mdstats.info",
        "rentry.co",
    )

    /** Hosts we treat as legitimate player embeds (main-frame must stay here). */
    private val playerHostFragments = listOf(
        "vsembed.su", "vidsrc", "vidfast.vc", "vidlove.cc", "aether.ist",
        "vidrift.net", "vidrift.in", "vidnest.fun", "frembed.uno", "frembed.bar",
        "kinohub.vip", "hianime", "megacloud", "rabbitstream", "dokicloud",
        "2embed", "player.vidlove", "embed.vidrift",
    )

    /** Port of siteTweaks.js SITE_RULES — soft CSS only (no full-page blanking). */
    private val siteRules: List<Pair<List<String>, String>> = listOf(
        listOf("on.kinohub.vip") to onlyElementCss("section.player_section"),
        listOf("aether.ist", "aether") to hideCss(
            ".top-content",
            """[id="__overlayRouter::episodes"]""",
            """[id="__overlayRouter::episodes"] + button""",
        ) + "\n" + softPlayerCss(),
        listOf("vidnest.fun") to hideCss(".popup-selector", "#overlay-id") + "\n" + softPlayerCss(),
        listOf("frembed.uno", "frembed") to hideCss(".popup-selector") + "\n" + softPlayerCss(),
        listOf("vsembed.su", "vidsrc") to softPlayerCss(),
        listOf("vidfast.vc") to softPlayerCss(),
        listOf("vidlove.cc", "player.vidlove.cc") to softPlayerCss(),
        listOf("vidrift.net", "embed.vidrift.net") to softPlayerCss(),
    )

    fun isBlocked(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return blockedHostFragments.any { host.contains(it) }
    }

    fun isPlayerHost(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return playerHostFragments.any { host == it || host.endsWith(".$it") || host.contains(it) }
    }

    fun sameSite(a: String, b: String): Boolean {
        val ha = hostOf(a) ?: return false
        val hb = hostOf(b) ?: return false
        if (ha == hb) return true
        return ha.endsWith(".$hb") || hb.endsWith(".$ha")
    }

    fun blockedResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    /** True if this URL is OK as the WebView main document (embed / known player). */
    fun isAllowedPlayerPage(url: String, embedUrl: String = ""): Boolean {
        if (url.isBlank() || url.startsWith("about:") || url.startsWith("javascript:")) return true
        if (isBlocked(url)) return false
        if (embedUrl.isNotBlank() && sameSite(url, embedUrl)) return true
        if (isPlayerHost(url)) return true
        return false
    }

    /**
     * @param embedUrl original player URL — main-frame navigations away from it / player hosts are blocked.
     */
    fun shouldAllowNavigation(request: WebResourceRequest?, embedUrl: String = ""): Boolean {
        val target = request?.url?.toString().orEmpty()
        if (target.isBlank() || target.startsWith("about:") || target.startsWith("javascript:")) return true
        if (isBlocked(target)) return false

        // Subframe (CDN / nested player iframe) — allow unless blocked above.
        if (request?.isForMainFrame == false) return true

        return isAllowedPlayerPage(target, embedUrl)
    }

    fun cssForUrl(url: String): String {
        val host = hostOf(url) ?: return interstitialHideCss()
        // Unknown / escaped pages: only hide interstitials — never blank the whole document.
        if (!isPlayerHost(url)) return interstitialHideCss()
        val rule = siteRules.firstOrNull { (hosts, _) ->
            hosts.any { h -> host == h || host.endsWith(".$h") || h in host }
        }?.second
        return (rule ?: softPlayerCss()) + "\n" + interstitialHideCss()
    }

    /** CSS + Notification stubs + age-gate removal. Safe to re-run. */
    fun injectScript(pageUrl: String): String {
        val css = cssForUrl(pageUrl)
        return """
            (function(){
              try {
                var id = 'streambert-tv-hardening';
                var old = document.getElementById(id);
                if (old) old.remove();
                var s = document.createElement('style');
                s.id = id;
                s.type = 'text/css';
                s.appendChild(document.createTextNode(${css.toJsString()}));
                (document.head || document.documentElement).appendChild(s);
              } catch (e) {}
              try { $NOTIFICATION_STUB } catch (e) {}
              try { $OVERLAY_NAV; $DISMISS_FN; dismissGates(); } catch (e) {}
            })();
        """.trimIndent()
    }

    fun dismissInterstitialScript(): String = """
        (function(){
          try { $NOTIFICATION_STUB } catch (e) {}
          try { $OVERLAY_NAV; $DISMISS_FN; return dismissGates(); } catch (e) { return 'err'; }
        })();
    """.trimIndent()

    /**
     * Remote overlay control for provider ad banners.
     * action: "scan" | "left" | "right" | "up" | "down" | "ok" | "close"
     */
    fun overlayRemoteScript(action: String): String {
        val safe = action.replace("\"", "").replace("'", "").lowercase(Locale.US)
        return """
            (function(){
              try { $NOTIFICATION_STUB } catch (e) {}
              try {
                $OVERLAY_NAV;
                return streambertOverlayNav(${safe.toJsString()});
              } catch (e) { return 'err:'+e; }
            })();
        """.trimIndent()
    }

    fun tryPlayScript(): String = """
        (function(){
          function clickEl(el){
            try {
              el.dispatchEvent(new MouseEvent('click', {bubbles:true,cancelable:true,view:window}));
              if (typeof el.click === 'function') el.click();
            } catch(e) {}
          }
          try { $OVERLAY_NAV; $DISMISS_FN; dismissGates(); streambertOverlayNav('close'); } catch(e) {}
          function tryPlay(root){
            try {
              root.querySelectorAll('video').forEach(function(v){
                try {
                  v.setAttribute('playsinline','');
                  v.playsInline = true;
                  v.muted = false;
                  v.volume = 1;
                  var p = v.play();
                  if (p && p.catch) p.catch(function(){});
                } catch(e) {}
              });
              [
                'button[aria-label*="Play" i]',
                'button[title*="Play" i]',
                '.vjs-big-play-button',
                '.jw-icon-display',
                '.plyr__control--overlaid',
                '[class*="big-play"]',
                'button.play'
              ].forEach(function(sel){
                root.querySelectorAll(sel).forEach(clickEl);
              });
            } catch(e) {}
          }
          tryPlay(document);
          document.querySelectorAll('iframe').forEach(function(frame){
            try {
              var doc = frame.contentDocument || frame.contentWindow.document;
              if (doc) tryPlay(doc);
            } catch(e) {}
          });
          return 'ok';
        })();
    """.trimIndent()

    /**
     * Seek the active embed player by [deltaSeconds] (negative = rewind).
     * Tries HTML5 video, JW Player, and Video.js across same-origin iframes.
     */
    fun seekByScript(deltaSeconds: Int): String {
        val delta = deltaSeconds.coerceIn(-600, 600)
        return """
            (function(){
              var delta = $delta;
              var reports = [];
              function fmt(t){
                if (!isFinite(t) || t < 0) return '?';
                var s = Math.floor(t % 60), m = Math.floor((t / 60) % 60), h = Math.floor(t / 3600);
                function p(n){ return (n < 10 ? '0' : '') + n; }
                return h > 0 ? (h+':'+p(m)+':'+p(s)) : (m+':'+p(s));
              }
              function clamp(v, t){
                var d = v.duration;
                if (!isFinite(d) || d <= 0) { v.currentTime = Math.max(0, t); return v.currentTime; }
                v.currentTime = Math.max(0, Math.min(d - 0.25, t));
                return v.currentTime;
              }
              function eachDoc(fn){
                try { fn(document, window); } catch(e) {}
                try {
                  document.querySelectorAll('iframe').forEach(function(frame){
                    try {
                      var idoc = frame.contentDocument || (frame.contentWindow && frame.contentWindow.document);
                      if (idoc) fn(idoc, frame.contentWindow || window);
                    } catch(e) {}
                  });
                } catch(e) {}
              }
              eachDoc(function(doc, win){
                try {
                  doc.querySelectorAll('video').forEach(function(v){
                    try {
                      if (v.readyState < 1 && !(v.duration > 0)) return;
                      var next = clamp(v, (v.currentTime || 0) + delta);
                      reports.push('HTML5 '+fmt(next)+(isFinite(v.duration)?('/'+fmt(v.duration)):''));
                    } catch(e) {}
                  });
                } catch(e) {}
                try {
                  if (win && typeof win.jwplayer === 'function') {
                    var p = win.jwplayer();
                    if (p && p.getPosition && p.seek) {
                      var pos = p.getPosition() || 0;
                      var dur = (p.getDuration && p.getDuration()) || 0;
                      var np = Math.max(0, pos + delta);
                      if (dur > 0) np = Math.min(dur - 0.25, np);
                      p.seek(np);
                      reports.push('JW '+fmt(np)+(dur>0?('/'+fmt(dur)):''));
                    }
                  }
                } catch(e) {}
                try {
                  if (win && win.videojs) {
                    doc.querySelectorAll('.video-js').forEach(function(el){
                      try {
                        var vp = win.videojs.getPlayer(el);
                        if (!vp || !vp.currentTime) return;
                        var cur = vp.currentTime() || 0;
                        var dur = (vp.duration && vp.duration()) || 0;
                        var np = Math.max(0, cur + delta);
                        if (dur > 0) np = Math.min(dur - 0.25, np);
                        vp.currentTime(np);
                        reports.push('VJS '+fmt(np)+(dur>0?('/'+fmt(dur)):''));
                      } catch(e) {}
                    });
                  }
                } catch(e) {}
              });
              if (!reports.length) return 'Seek: no video found';
              var sign = delta >= 0 ? ('+'+delta+'s') : (delta+'s');
              return 'Seek '+sign+' → '+reports[0];
            })();
        """.trimIndent()
    }

    /**
     * Temporarily disable pointer-events on high z-index overlays so a cursor click
     * reaches real player controls (CC / gear) instead of invisible ad layers.
     */
    fun disarmOverlaysScript(): String = """
        (function(){
          var restored = window.__streambertDisarm || [];
          // Re-arm any previous pass first
          try {
            restored.forEach(function(item){
              try { item.el.style.pointerEvents = item.pe; } catch(e) {}
            });
          } catch(e) {}
          restored = [];
          function keep(el){
            var cls = ((el.className && String(el.className)) || '') + ' ' + (el.id || '');
            if (/control|player|vjs|jwplayer|jw-|plyr|caption|setting|menu|progress|video-js|overlay-play/i.test(cls)) return true;
            try {
              if (el.closest && el.closest('video, .jwplayer, .video-js, .plyr, #player, .player, .vjs-control-bar, .jw-controls')) return true;
            } catch(e) {}
            return false;
          }
          function disarm(doc, win){
            if (!doc) return;
            var W = (win && win.innerWidth) || 1;
            var H = (win && win.innerHeight) || 1;
            try {
              doc.querySelectorAll('a,div,iframe,section,aside,span').forEach(function(el){
                try {
                  if (keep(el)) return;
                  var st = (win || window).getComputedStyle(el);
                  var zi = parseInt(st.zIndex, 10) || 0;
                  var fixed = st.position === 'fixed' || st.position === 'absolute';
                  var r = el.getBoundingClientRect();
                  if (r.width < 8 || r.height < 8) return;
                  var coversControls = r.bottom > H * 0.72 && r.width > 40;
                  var bigOverlay = fixed && (zi >= 100 || (r.width * r.height > W * H * 0.2));
                  var adLink = el.tagName === 'A' && coversControls;
                  if (!(bigOverlay || adLink || (fixed && zi >= 1000))) return;
                  restored.push({ el: el, pe: el.style.pointerEvents });
                  el.style.pointerEvents = 'none';
                } catch(e) {}
              });
            } catch(e) {}
            try {
              doc.querySelectorAll('iframe').forEach(function(frame){
                try {
                  var idoc = frame.contentDocument || (frame.contentWindow && frame.contentWindow.document);
                  disarm(idoc, frame.contentWindow || win);
                } catch(e) {}
              });
            } catch(e) {}
          }
          disarm(document, window);
          window.__streambertDisarm = restored;
          window.__streambertRearm = function(){
            try {
              (window.__streambertDisarm || []).forEach(function(item){
                try { item.el.style.pointerEvents = item.pe; } catch(e) {}
              });
              window.__streambertDisarm = [];
            } catch(e) {}
          };
          return 'disarmed:'+restored.length;
        })();
    """.trimIndent()

    fun rearmOverlaysScript(): String = """
        (function(){ try { if (window.__streambertRearm) window.__streambertRearm(); return 'rearmed'; } catch(e){ return 'err'; } })();
    """.trimIndent()

    /**
     * Cycle audio or text tracks inside the embed (HTML5 / JW / VideoJS / menu click fallback).
     * kind: "audio" | "text"
     */
    fun cycleWebTrackScript(kind: String): String {
        val safe = if (kind == "audio") "audio" else "text"
        return """
            (function(){
              var kind = '$safe';
              var reports = [];
              function labelOf(t, i){
                return (t && (t.label || t.name || t.language || t.lang || ('#'+i))) || ('#'+i);
              }
              function eachDoc(fn){
                try { fn(document, window); } catch(e) {}
                try {
                  document.querySelectorAll('iframe').forEach(function(frame){
                    try {
                      var idoc = frame.contentDocument || (frame.contentWindow && frame.contentWindow.document);
                      if (idoc) fn(idoc, frame.contentWindow || window);
                    } catch(e) {}
                  });
                } catch(e) {}
              }
              function cycleHtml5(doc){
                doc.querySelectorAll('video').forEach(function(v){
                  try {
                    if (kind === 'audio' && v.audioTracks && v.audioTracks.length > 1) {
                      var tracks = v.audioTracks;
                      var cur = 0;
                      for (var i = 0; i < tracks.length; i++) if (tracks[i].enabled) cur = i;
                      var next = (cur + 1) % tracks.length;
                      for (var j = 0; j < tracks.length; j++) tracks[j].enabled = (j === next);
                      reports.push('HTML5 audio → '+labelOf(tracks[next], next));
                    }
                    if (kind === 'text' && v.textTracks && v.textTracks.length) {
                      var tt = v.textTracks;
                      var modes = [];
                      for (var i = 0; i < tt.length; i++) {
                        if (tt[i].kind === 'subtitles' || tt[i].kind === 'captions' || tt[i].kind === 'forced') modes.push(i);
                      }
                      if (!modes.length) for (var k = 0; k < tt.length; k++) modes.push(k);
                      var cur = -1;
                      for (var m = 0; m < modes.length; m++) if (tt[modes[m]].mode === 'showing') cur = m;
                      var next = (cur + 1) % (modes.length + 1); // last = off
                      for (var n = 0; n < modes.length; n++) tt[modes[n]].mode = 'disabled';
                      if (next < modes.length) {
                        tt[modes[next]].mode = 'showing';
                        reports.push('HTML5 subs → '+labelOf(tt[modes[next]], modes[next]));
                      } else {
                        reports.push('HTML5 subs → Off');
                      }
                    }
                  } catch(e) {}
                });
              }
              function cycleJw(){
                try {
                  if (typeof jwplayer !== 'function') return;
                  var p = jwplayer();
                  if (!p) return;
                  if (kind === 'audio' && p.getAudioTracks && p.setCurrentAudioTrack) {
                    var at = p.getAudioTracks() || [];
                    if (at.length > 1) {
                      var ci = p.getCurrentAudioTrack();
                      var ni = (ci + 1) % at.length;
                      p.setCurrentAudioTrack(ni);
                      reports.push('JW audio → '+labelOf(at[ni], ni));
                    }
                  }
                  if (kind === 'text' && p.getCaptionsList && p.setCurrentCaptions) {
                    var caps = p.getCaptionsList() || [];
                    if (caps.length) {
                      var ci = p.getCurrentCaptions();
                      var ni = (ci + 1) % caps.length;
                      p.setCurrentCaptions(ni);
                      reports.push('JW subs → '+labelOf(caps[ni], ni));
                    }
                  }
                } catch(e) {}
              }
              function cycleVideoJs(doc){
                try {
                  if (!doc.defaultView || !doc.defaultView.videojs) return;
                  var players = doc.querySelectorAll('.video-js');
                  players.forEach(function(el){
                    try {
                      var p = doc.defaultView.videojs.getPlayer(el);
                      if (!p) return;
                      if (kind === 'audio' && p.audioTracks) {
                        var at = p.audioTracks();
                        if (at && at.length > 1) {
                          var cur = 0;
                          for (var i = 0; i < at.length; i++) if (at[i].enabled) cur = i;
                          var next = (cur + 1) % at.length;
                          for (var j = 0; j < at.length; j++) at[j].enabled = (j === next);
                          reports.push('VJS audio → '+labelOf(at[next], next));
                        }
                      }
                      if (kind === 'text' && p.textTracks) {
                        var tt = p.textTracks();
                        if (tt && tt.length) {
                          var cur = -1;
                          for (var i = 0; i < tt.length; i++) if (tt[i].mode === 'showing') cur = i;
                          var next = (cur + 1) % (tt.length + 1);
                          for (var j = 0; j < tt.length; j++) tt[j].mode = 'disabled';
                          if (next < tt.length) {
                            tt[next].mode = 'showing';
                            reports.push('VJS subs → '+labelOf(tt[next], next));
                          } else reports.push('VJS subs → Off');
                        }
                      }
                    } catch(e) {}
                  });
                } catch(e) {}
              }
              function clickFallback(doc){
                if (reports.length) return;
                var sels = kind === 'audio'
                  ? ['button[aria-label*="audio" i]','button[title*="audio" i]','[class*="audio" i]','[aria-label*="language" i]']
                  : ['button[aria-label*="caption" i]','button[aria-label*="subtitle" i]','button[title*="caption" i]','.vjs-subs-caps-button','.jw-icon-cc','[class*="caption" i]'];
                for (var s = 0; s < sels.length; s++) {
                  var nodes = doc.querySelectorAll(sels[s]);
                  for (var i = 0; i < nodes.length; i++) {
                    try {
                      var el = nodes[i];
                      var r = el.getBoundingClientRect();
                      if (r.width < 4 || r.height < 4) continue;
                      el.click();
                      reports.push('opened:'+sels[s]);
                      return;
                    } catch(e) {}
                  }
                }
              }
              eachDoc(function(doc){ cycleHtml5(doc); cycleVideoJs(doc); clickFallback(doc); });
              cycleJw();
              return reports.length ? reports.join(' | ') : 'No '+kind+' tracks found in this player';
            })();
        """.trimIndent()
    }

    fun muteAndPauseScript(): String = """
        (function(){
          document.querySelectorAll('video,audio').forEach(function(v){
            try { v.muted = true; v.volume = 0; v.pause(); } catch(e) {}
          });
        })();
    """.trimIndent()

    fun killMediaScript(): String = """
        (function(){
          document.querySelectorAll('video,audio').forEach(function(v){
            try { v.pause(); v.muted = true; v.removeAttribute('src'); v.load(); } catch(e) {}
          });
        })();
    """.trimIndent()

    /**
     * Soft player styling: hide common ads, keep the page usable.
     * Avoids `visibility:hidden` on the whole body (that caused black screens
     * when a control click briefly navigated away from `<video>`).
     */
    private fun softPlayerCss(): String = """
        html, body {
          background: #000 !important;
          margin: 0 !important;
        }
        .ads, .ad, .advert, .adsbygoogle,
        [class*="adsbygoogle"], iframe[src*="doubleclick"], iframe[src*="googlesyndication"],
        iframe[src*="profitableratecpm"], iframe[id*="google_ads" i] {
          display: none !important;
          visibility: hidden !important;
          pointer-events: none !important;
          width: 0 !important;
          height: 0 !important;
        }
    """.trimIndent()

    private fun interstitialHideCss(): String = """
        /* Fake age / push / "CONTINUAR" / download interstitials */
        [class*="push" i], [id*="push" i],
        [class*="notif" i], [id*="notif" i],
        [class*="permission" i], [id*="permission" i],
        [class*="age-gate" i], [id*="age-gate" i],
        [class*="agegate" i], [id*="agegate" i],
        .popup-selector, #overlay-id,
        iframe[src*="rentry"], a[href*="rentry.co"] {
          display: none !important;
          visibility: hidden !important;
          pointer-events: none !important;
          opacity: 0 !important;
        }
    """.trimIndent()

    private fun onlyElementCss(selector: String): String = """
        html, body {
          overflow: hidden !important;
          background: #000 !important;
          margin: 0 !important;
          height: 100% !important;
          width: 100% !important;
        }
        body * { visibility: hidden !important; }
        $selector, $selector * { visibility: visible !important; }
        $selector {
          position: fixed !important;
          inset: 0 !important;
          width: 100vw !important;
          height: 100vh !important;
          max-width: none !important;
          margin: 0 !important;
          z-index: 2147483647 !important;
          background: #000 !important;
        }
        .ads, .ad, .advert, .adsbygoogle,
        [class*="adsbygoogle"], iframe[src*="doubleclick"], iframe[src*="googlesyndication"] {
          display: none !important;
          visibility: hidden !important;
          pointer-events: none !important;
        }
    """.trimIndent()

    private fun hideCss(vararg selectors: String): String =
        selectors.joinToString(",\n") + " { display: none !important; }"

    private fun hostOf(url: String): String? =
        runCatching { java.net.URI(url).host?.lowercase(Locale.US) }.getOrNull()

    private fun String.toJsString(): String =
        "\"" + replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "") + "\""

    // Shared JS fragments (embedded into Kotlin string templates above).
    private const val NOTIFICATION_STUB = """
      if (!window.__streambertNotifStub) {
        window.__streambertNotifStub = true;
        try {
          var Denied = Promise.resolve('denied');
          window.Notification = function(){};
          window.Notification.permission = 'denied';
          window.Notification.requestPermission = function(){ return Denied; };
          if (navigator.permissions && navigator.permissions.query) {
            var origQ = navigator.permissions.query.bind(navigator.permissions);
            navigator.permissions.query = function(desc){
              try {
                if (desc && String(desc.name||'').toLowerCase() === 'notifications') {
                  return Promise.resolve({ state: 'denied', onchange: null, addEventListener: function(){}, removeEventListener: function(){} });
                }
              } catch(e) {}
              return origQ(desc);
            };
          }
        } catch(e) {}
        try {
          var open = window.open;
          window.open = function(){ return null; };
        } catch(e) {}
      }
    """

    private const val OVERLAY_NAV = """
      function streambertOverlayNav(action){
        action = String(action || 'scan');
        function textOf(el){
          try { return (el.innerText || el.textContent || '').toLowerCase().replace(/\s+/g,' ').trim(); } catch(e){ return ''; }
        }
        function visible(el, win){
          try {
            if (!el || !el.getBoundingClientRect) return false;
            var r = el.getBoundingClientRect();
            if (r.width < 8 || r.height < 8) return false;
            var st = (win || window).getComputedStyle(el);
            if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
            return true;
          } catch(e){ return false; }
        }
        function isClose(el){
          var t = textOf(el);
          var aria = ((el.getAttribute && (el.getAttribute('aria-label')||'')) || '').toLowerCase();
          var title = ((el.getAttribute && (el.getAttribute('title')||'')) || '').toLowerCase();
          var cls = (el.className && String(el.className).toLowerCase()) || '';
          if (t === 'x' || t === '×' || t === '✕' || t === 'close' || t === 'cerrar' || t === 'cerrar anuncio') return true;
          if (aria.indexOf('close') !== -1 || aria.indexOf('cerrar') !== -1 || aria.indexOf('dismiss') !== -1) return true;
          if (title.indexOf('close') !== -1 || title.indexOf('cerrar') !== -1) return true;
          if (cls.indexOf('close') !== -1 || cls.indexOf('dismiss') !== -1 || cls.indexOf('cerrar') !== -1) return true;
          return false;
        }
        function isDangerCta(el){
          var t = textOf(el);
          return t === 'de acuerdo' || t === 'deacuerdo' || t.indexOf('de acuerdo') !== -1 ||
                 t === 'aceptar oferta' || t.indexOf('ganar') !== -1 || t.indexOf('dólares') !== -1 ||
                 t.indexOf('dolares') !== -1 || t.indexOf('strategy') !== -1;
        }
        function isUseful(el){
          var t = textOf(el);
          if (isClose(el)) return true;
          if (isDangerCta(el)) return true; // selectable, but never auto-default
          if (t === 'continuar' || t === 'continue' || t === 'permitir' || t === 'allow' ||
              t === 'reproducir video' || t === 'play video' || t === 'play' || t === 'ok' ||
              t === 'aceptar' || t === 'accept' || t === 'ver ahora') return true;
          return false;
        }
        function clickEl(el){
          try {
            el.focus && el.focus();
            el.dispatchEvent(new MouseEvent('pointerdown', {bubbles:true,cancelable:true,view:window}));
            el.dispatchEvent(new MouseEvent('mousedown', {bubbles:true,cancelable:true,view:window}));
            el.dispatchEvent(new MouseEvent('mouseup', {bubbles:true,cancelable:true,view:window}));
            el.dispatchEvent(new MouseEvent('click', {bubbles:true,cancelable:true,view:window}));
            if (typeof el.click === 'function') el.click();
            return true;
          } catch(e){ return false; }
        }
        function collectFrom(doc, win, out){
          if (!doc) return;
          var sels = 'button,a,[role="button"],input[type="button"],input[type="submit"],[aria-label],[title],div,span,i,svg';
          try {
            doc.querySelectorAll(sels).forEach(function(el){
              if (!visible(el, win)) return;
              if (!isUseful(el) && !isClose(el)) return;
              // Prefer leaf-ish controls
              var r = el.getBoundingClientRect();
              if (r.width > (win.innerWidth * 0.95) && r.height > (win.innerHeight * 0.7)) return;
              out.push({ el: el, win: win, close: isClose(el), danger: isDangerCta(el),
                x: r.left + r.width/2, y: r.top + r.height/2, label: textOf(el).slice(0,40) });
            });
          } catch(e) {}
          try {
            doc.querySelectorAll('iframe').forEach(function(frame){
              try {
                var idoc = frame.contentDocument || (frame.contentWindow && frame.contentWindow.document);
                var iwin = frame.contentWindow || win;
                collectFrom(idoc, iwin, out);
              } catch(e) {}
            });
          } catch(e) {}
        }
        function ensureStyle(doc){
          try {
            if (doc.getElementById('streambert-tv-nav')) return;
            var s = doc.createElement('style');
            s.id = 'streambert-tv-nav';
            s.textContent = '.streambert-tv-focus{outline:4px solid #e50914 !important; outline-offset:3px !important; box-shadow:0 0 0 6px rgba(229,9,20,.35) !important; z-index:2147483646 !important;}';
            (doc.head || doc.documentElement).appendChild(s);
          } catch(e) {}
        }
        function clearFocus(targets){
          targets.forEach(function(t){
            try { t.el.classList && t.el.classList.remove('streambert-tv-focus'); } catch(e) {}
          });
        }
        function paint(targets, idx){
          clearFocus(targets);
          if (!targets.length) return;
          var t = targets[idx];
          try {
            ensureStyle(t.el.ownerDocument);
            t.el.classList.add('streambert-tv-focus');
            t.el.scrollIntoView({block:'center', inline:'center', behavior:'instant'});
          } catch(e) {}
        }
        var targets = [];
        collectFrom(document, window, targets);
        // Dedup overlapping
        targets = targets.filter(function(t, i, arr){
          return !arr.slice(0,i).some(function(o){
            return Math.abs(o.x - t.x) < 12 && Math.abs(o.y - t.y) < 12;
          });
        });
        // Prefer close buttons first in list for default OK
        targets.sort(function(a,b){
          if (a.close !== b.close) return a.close ? -1 : 1;
          if (a.danger !== b.danger) return a.danger ? 1 : -1;
          return (a.y - b.y) || (a.x - b.x);
        });
        if (!window.__streambertNav) window.__streambertNav = { idx: 0 };
        var st = window.__streambertNav;
        if (!targets.length) {
          st.idx = 0;
          return 'nav:0';
        }
        if (st.idx >= targets.length) st.idx = 0;
        if (action === 'scan') {
          // Default highlight = close if present
          st.idx = 0;
          paint(targets, st.idx);
          return 'nav:'+targets.length+':'+targets[st.idx].label;
        }
        if (action === 'left' || action === 'up') {
          st.idx = (st.idx - 1 + targets.length) % targets.length;
          paint(targets, st.idx);
          return 'sel:'+targets[st.idx].label;
        }
        if (action === 'right' || action === 'down') {
          st.idx = (st.idx + 1) % targets.length;
          paint(targets, st.idx);
          return 'sel:'+targets[st.idx].label;
        }
        if (action === 'close') {
          var closer = targets.find(function(t){ return t.close; });
          if (closer) { clickEl(closer.el); return 'clicked-close'; }
          // Fall back: hide highest fixed dialog-like node containing CTAs
          try {
            Array.prototype.slice.call(document.querySelectorAll('div,section,aside,dialog')).forEach(function(el){
              var t = textOf(el);
              if (!t) return;
              if (t.indexOf('de acuerdo') !== -1 || t.indexOf('dólares') !== -1 || t.indexOf('dolares') !== -1 ||
                  t.indexOf('continuar') !== -1 || t.indexOf('permitir') !== -1 || t.indexOf('reproducir video') !== -1) {
                var stl = window.getComputedStyle(el);
                if (stl.position === 'fixed' || stl.position === 'absolute' || (parseInt(stl.zIndex,10)||0) >= 50) {
                  el.style.setProperty('display','none','important');
                  el.remove();
                }
              }
            });
          } catch(e) {}
          return 'close-fallback';
        }
        if (action === 'ok') {
          paint(targets, st.idx);
          var cur = targets[st.idx];
          // Safety: if somehow on danger CTA without user cycling, prefer close
          if (cur.danger) {
            var c2 = targets.find(function(t){ return t.close; });
            if (c2) cur = c2;
          }
          clickEl(cur.el);
          return 'clicked:'+cur.label;
        }
        return 'noop';
      }
    """

    private const val DISMISS_FN = """
      function dismissGates(){
        var hit = 0;
        var markers = [
          'mayor de 18', 'over 18', 'permitir', 'allow', 'atención', 'atencion',
          'notification', 'notificacion', 'notificación', 'enable notifications',
          'click allow', 'haz clic',
          'reproducir video', 'descargar video', 'continuar', 'play video', 'download video',
          'continue', 'watch now', 'ver ahora',
          'de acuerdo', 'dólares', 'dolares', 'desde casa', 'estrategia online', 'victoria secreta',
          'mudanza online', 'gana dinero', 'más', 'ok.'
        ];
        var safeClickLabels = [
          'continuar', 'continue', 'permitir', 'allow',
          'reproducir', 'reproducir video', 'play', 'play video',
          'ver ahora', 'watch now', 'close', 'cerrar', 'x', '×', '✕', 'ok', 'ok.'
        ];
        // Never auto-click these — they open ads / offers
        var dangerLabels = ['de acuerdo', 'aceptar oferta', 'instalar', 'download', 'descargar', 'más', 'mas'];
        function textOf(el){
          try { return (el.innerText || el.textContent || '').toLowerCase().replace(/\s+/g,' ').trim(); } catch(e){ return ''; }
        }
        function looksLikeGate(el){
          var t = textOf(el);
          if (!t || t.length > 1600) return false;
          return markers.some(function(m){ return t.indexOf(m) !== -1; });
        }
        function isDanger(el){
          var t = textOf(el);
          return dangerLabels.some(function(d){ return t === d || t.indexOf(d) !== -1; });
        }
        function isClose(el){
          var t = textOf(el);
          var aria = ((el.getAttribute && (el.getAttribute('aria-label')||'')) || '').toLowerCase();
          var cls = (el.className && String(el.className).toLowerCase()) || '';
          return t === 'x' || t === '×' || t === '✕' || t === 'close' || t === 'cerrar' ||
                 aria.indexOf('close') !== -1 || aria.indexOf('cerrar') !== -1 ||
                 cls.indexOf('close') !== -1 || cls.indexOf('dismiss') !== -1;
        }
        function clickEl(el){
          try {
            el.dispatchEvent(new MouseEvent('pointerdown', {bubbles:true,cancelable:true,view:window}));
            el.dispatchEvent(new MouseEvent('mousedown', {bubbles:true,cancelable:true,view:window}));
            el.dispatchEvent(new MouseEvent('mouseup', {bubbles:true,cancelable:true,view:window}));
            el.dispatchEvent(new MouseEvent('click', {bubbles:true,cancelable:true,view:window}));
            if (typeof el.click === 'function') el.click();
            hit++;
          } catch(e) {}
        }
        function nuke(el){
          try {
            el.style.setProperty('display','none','important');
            el.style.setProperty('visibility','hidden','important');
            el.style.setProperty('pointer-events','none','important');
            el.style.setProperty('opacity','0','important');
            el.remove();
            hit++;
          } catch(e) {}
        }
        function dismissIn(doc){
          if (!doc) return;
          // 1) Always prefer close/X on ad dialogs
          try {
            doc.querySelectorAll('button,a,[role="button"],div,span,i').forEach(function(el){
              if (!isClose(el)) return;
              var parent = el.closest && el.closest('div,section,aside,dialog');
              if (parent && looksLikeGate(parent)) clickEl(el);
              else if (isClose(el)) {
                // Small X controls near center overlays
                try {
                  var r = el.getBoundingClientRect();
                  if (r.width <= 64 && r.height <= 64) clickEl(el);
                } catch(e) {}
              }
            });
          } catch(e) {}
          // 2) Safe play/continue only (never DE ACUERDO)
          try {
            doc.querySelectorAll('button,a,[role="button"],div,span').forEach(function(el){
              var t = textOf(el);
              if (isDanger(el)) return;
              var matched = safeClickLabels.some(function(l){ return t === l; });
              if (!matched) return;
              if (t.indexOf('descargar') !== -1 || t.indexOf('download') !== -1) return;
              var parent = el.closest && (el.closest('div,section,aside,dialog,form') || el.parentElement);
              if ((parent && looksLikeGate(parent)) || t.length <= 16) clickEl(el);
            });
          } catch(e) {}
          // 3) Nuke residual scam / age / continuar cards
          try {
            Array.prototype.slice.call(doc.querySelectorAll('div,section,aside,dialog,article')).forEach(function(el){
              try {
                var st = doc.defaultView ? doc.defaultView.getComputedStyle(el) : null;
                var zi = st ? (parseInt(st.zIndex, 10) || 0) : 0;
                var fixed = st && (st.position === 'fixed' || st.position === 'absolute');
                var t = textOf(el);
                var isScam = t.indexOf('de acuerdo') !== -1 || t.indexOf('dólares') !== -1 || t.indexOf('dolares') !== -1 ||
                             t.indexOf('estrategia') !== -1 || t.indexOf('victoria secreta') !== -1;
                var isContinueCard =
                  (t.indexOf('continuar') !== -1 || t.indexOf('continue') !== -1) &&
                  (t.indexOf('reproducir') !== -1 || t.indexOf('descargar') !== -1 || t.indexOf('play video') !== -1 || t.indexOf('download') !== -1);
                if (!looksLikeGate(el) && !isContinueCard && !isScam) return;
                if (!fixed && zi < 50 && !isContinueCard && !isScam) return;
                var closer = null;
                var safeBtn = null;
                el.querySelectorAll('button,a,[role="button"],div,span,i').forEach(function(c){
                  if (isClose(c)) closer = closer || c;
                  var ct = textOf(c);
                  if (!isDanger(c) && (ct === 'continuar' || ct === 'continue' || ct === 'reproducir video' || ct === 'play video')) {
                    safeBtn = safeBtn || c;
                  }
                });
                if (closer) clickEl(closer);
                else if (safeBtn) clickEl(safeBtn);
                nuke(el);
              } catch(e) {}
            });
          } catch(e) {}
          try {
            doc.querySelectorAll('a[href*="rentry"], [class*="banner" i], [id*="banner" i]').forEach(function(el){
              var t = textOf(el);
              if (t.indexOf('rentry') !== -1 || t.indexOf('bookmark') !== -1 || t.indexOf('official links') !== -1) {
                nuke(el.closest('div,section,aside') || el);
              }
            });
          } catch(e) {}
        }
        dismissIn(document);
        try {
          document.querySelectorAll('iframe').forEach(function(frame){
            try {
              var idoc = frame.contentDocument || (frame.contentWindow && frame.contentWindow.document);
              dismissIn(idoc);
            } catch(e) {}
          });
        } catch(e) {}
        try { streambertOverlayNav('close'); } catch(e) {}
        return 'dismissed:'+hit;
      }
    """
}


