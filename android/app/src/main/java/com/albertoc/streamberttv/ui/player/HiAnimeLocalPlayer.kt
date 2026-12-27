package com.albertoc.streamberttv.ui.player

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.albertoc.streamberttv.data.source.HiAnime
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Plays a resolved HiAnime stream with hls.js inside the player WebView, like desktop Streambert's
 * local player server. The page lives on a fake origin answered from shouldInterceptRequest, and every
 * playlist, segment and subtitle goes through /proxy so the stream host sees the embed site as Referer
 * (it rejects foreign Origins). Every route needs a random per-session token.
 */
class HiAnimeLocalPlayer(private val context: Context) {
    private val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    @Volatile
    private var stream: HiAnime.Stream? = null

    fun set(value: HiAnime.Stream) {
        stream = value
    }

    fun clear() {
        stream = null
    }

    fun pageUrl(): String = "$ORIGIN/player?t=$token"

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url ?: return null
        if (url.scheme != "https" || url.host != HOST) return null
        if (request.method != "GET" || !tokenMatches(url)) return status(403, "Forbidden")
        val current = stream ?: return status(404, "Not Found")
        return when (url.path) {
            "/player" -> html(buildPage(current))
            "/hls.js" -> runCatching {
                response("application/javascript", 200, "OK", context.assets.open("hianime/hls.min.js"), cacheable = true)
            }.getOrElse { status(500, "hls.js missing") }
            "/proxy" -> proxy(url.getQueryParameter("url").orEmpty(), current, request.requestHeaders["Range"] ?: request.requestHeaders["range"])
            else -> status(404, "Not Found")
        }
    }

    private fun tokenMatches(url: Uri): Boolean {
        val given = url.getQueryParameter("t").orEmpty().toByteArray()
        return MessageDigest.isEqual(given, token.toByteArray())
    }

    private fun proxied(target: String): String =
        "/proxy?t=$token&url=${URLEncoder.encode(target, "UTF-8").replace("+", "%20")}"

    private fun buildPage(current: HiAnime.Stream): String {
        val track = current.subtitleUrl?.let { sub ->
            val label = current.subtitleLabel?.takeIf { it.isNotBlank() } ?: "Subtitles"
            """<track kind="subtitles" src="${escapeAttr(proxied(sub))}" srclang="en" label="${escapeAttr(label)}" default>"""
        }.orEmpty()
        return """
            <!DOCTYPE html>
            <html><head><meta charset="utf-8">
            <style>*{margin:0;padding:0;box-sizing:border-box}html,body{width:100%;height:100%;background:#000;overflow:hidden}video{width:100%;height:100%;object-fit:contain;display:block}video::cue{font-size:4.2vh;background:rgba(0,0,0,.55)}</style>
            </head><body>
            <video id="v" playsinline autoplay>$track</video>
            <script src="/hls.js?t=$token"></script>
            <script>
              var video = document.getElementById('v');
              var src = ${jsString(proxied(current.masterUrl))};
              if (window.Hls && Hls.isSupported()) {
                var hls = new Hls({ autoStartLoad: false });
                window.hls = hls;
                hls.loadSource(src);
                hls.attachMedia(video);
                hls.on(Hls.Events.MANIFEST_PARSED, function () {
                  // start on the best quality (like ani-cli); ABR may still adapt downwards
                  hls.startLevel = hls.levels.length - 1;
                  hls.startLoad(-1);
                  video.play().catch(function () {});
                });
                hls.on(Hls.Events.ERROR, function (_, data) {
                  if (!data.fatal) return;
                  if (data.type === Hls.ErrorTypes.NETWORK_ERROR) hls.startLoad();
                  else if (data.type === Hls.ErrorTypes.MEDIA_ERROR) hls.recoverMediaError();
                });
              } else if (video.canPlayType('application/vnd.apple.mpegurl')) {
                video.src = src;
              }
            </script>
            </body></html>
        """.trimIndent()
    }

    private fun proxy(target: String, current: HiAnime.Stream, range: String?): WebResourceResponse {
        val url = target.toHttpUrlOrNull() ?: return status(400, "Bad Request")
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", HiAnime.USER_AGENT)
            .header("Referer", current.referer)
            .header("Accept", "*/*")
            .apply { range?.let { header("Range", it) } }
            .build()
        val res = try {
            HiAnime.open(request)
        } catch (e: IOException) {
            return status(502, "Bad Gateway")
        }
        val path = res.request.url.encodedPath
        val contentType = res.header("Content-Type").orEmpty()
        val isPlaylist = path.endsWith(".m3u8", ignoreCase = true) || contentType.contains("mpegurl", ignoreCase = true)
        if (isPlaylist && res.code == 200) {
            val text = try {
                res.use { r -> r.body?.let { HiAnime.readLimitedText(it) }.orEmpty() }
            } catch (e: IOException) {
                return status(502, "Bad Gateway")
            }
            val out = if (text.trimStart().startsWith("#EXTM3U")) rewritePlaylist(text, res.request.url.toString()) else text
            return response("application/vnd.apple.mpegurl", 200, "OK", ByteArrayInputStream(out.toByteArray()))
        }
        val body = res.body ?: run {
            res.close()
            return status(502, "Bad Gateway")
        }
        // segments are served as .ts.jpg with an image type
        val mime = when {
            path.contains(".ts", ignoreCase = true) -> "video/mp2t"
            path.endsWith(".vtt", ignoreCase = true) -> "text/vtt"
            else -> contentType.substringBefore(';').trim().ifBlank { "application/octet-stream" }
        }
        val headers = buildMap {
            put("Cache-Control", "no-store")
            put("X-Content-Type-Options", "nosniff")
            listOf("Content-Length", "Content-Range", "Accept-Ranges").forEach { h -> res.header(h)?.let { put(h, it) } }
        }
        return WebResourceResponse(mime, null, res.code, res.message.ifBlank { "OK" }, headers, body.byteStream())
    }

    private fun rewritePlaylist(text: String, playlistUrl: String): String {
        val base = playlistUrl.toHttpUrlOrNull() ?: return text
        fun abs(u: String) = base.resolve(u)?.toString() ?: u
        return text.lines().joinToString("\n") { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> line
                t.startsWith("#") -> Regex("URI=\"([^\"]+)\"").replace(line) { m -> "URI=\"${proxied(abs(m.groupValues[1]))}\"" }
                else -> proxied(abs(t))
            }
        }
    }

    private fun html(body: String) = response("text/html", 200, "OK", ByteArrayInputStream(body.toByteArray()), charset = "utf-8")

    private fun status(code: Int, reason: String) =
        WebResourceResponse("text/plain", "utf-8", code, reason, mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))

    private fun response(
        mime: String,
        code: Int,
        reason: String,
        data: java.io.InputStream,
        charset: String? = null,
        cacheable: Boolean = false,
    ) = WebResourceResponse(
        mime,
        charset,
        code,
        reason,
        mapOf(
            "Cache-Control" to if (cacheable) "private, max-age=86400" else "no-store",
            "X-Content-Type-Options" to "nosniff",
        ),
        data,
    )

    private fun escapeAttr(s: String) =
        s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    private fun jsString(s: String): String = buildString {
        append('"')
        s.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '<' -> append("\\u003c")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\u2028', '\u2029' -> Unit
                else -> append(c)
            }
        }
        append('"')
    }

    companion object {
        const val HOST = "streambert.local"
        const val ORIGIN = "https://$HOST"
    }
}
