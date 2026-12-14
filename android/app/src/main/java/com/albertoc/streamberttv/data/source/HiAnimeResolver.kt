package com.albertoc.streamberttv.data.source

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Kotlin port of Streambert's src/ipc/hianime.js stream resolver.
 * Returns a master.m3u8 + Referer for ExoPlayer.
 */
class HiAnimeResolver(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {
    suspend fun resolve(
        title: String,
        episodeNumber: Int,
        mode: String = "sub",
    ): ResolvedStream = withContext(Dispatchers.IO) {
        val results = search(title)
        val show = results.firstOrNull()
            ?: throw IllegalStateException("HiAnime: no results for \"$title\"")
        val episodes = episodes(show.id)
        val ep = episodes.firstOrNull { it.number == episodeNumber.toString() }
            ?: episodes.firstOrNull()
            ?: throw IllegalStateException("HiAnime: no episodes for ${show.id}")
        stream(ep.epId, mode)
    }

    private data class SearchHit(val id: String, val title: String)
    private data class EpHit(val epId: String, val number: String)

    private fun search(query: String): List<SearchHit> {
        val q = URLEncoder.encode(query, "UTF-8").replace("+", "%20").replace("%20", "+")
        val html = curl("$BASE/search?keyword=$q", accept = "text/html")
        val main = html.substringBefore("""id="main-sidebar"""")
        val out = mutableListOf<SearchHit>()
        val re = Regex("""<h3 class="film-name">([\s\S]*?)</h3>""")
        for (m in re.findAll(main)) {
            val anchor = Regex("""<a\s+([^>]*)>""").find(m.groupValues[1]) ?: continue
            val attrs = anchor.groupValues[1]
            val href = attr(attrs, "href") ?: continue
            val title = attr(attrs, "title") ?: continue
            val id = href.substringBefore("?").trimEnd('/').substringAfterLast('/')
            if (id.isNotBlank()) out += SearchHit(id, decodeEntities(title))
        }
        return out
    }

    private fun episodes(showId: String): List<EpHit> {
        val numeric = showId.substringAfterLast('-')
        require(numeric.all { it.isDigit() }) { "Invalid show id" }
        val body = curl("$BASE/api/theme/episode/list/$numeric", referer = "$BASE/")
        val html = unwrapApiHtml(body)
        val out = mutableListOf<EpHit>()
        for (chunk in html.split("ep-item").drop(1)) {
            val number = attr(chunk, "data-number") ?: continue
            val epId = attr(chunk, "data-id") ?: continue
            if (!epId.all { it.isDigit() }) continue
            if (!chunk.contains("/watch/$showId?ep=")) continue
            out += EpHit(epId, number)
        }
        return out
    }

    private fun stream(epId: String, mode: String): ResolvedStream {
        val body = curl("$BASE/api/theme/episode/servers?episodeId=$epId", referer = "$BASE/")
        val html = unwrapApiHtml(body)
        var hash: String? = null
        for (chunk in html.split("server-item").drop(1)) {
            if (attr(chunk, "data-type") == mode && attr(chunk, "data-server-name") == SERVER) {
                hash = attr(chunk, "data-hash")
                if (hash != null) break
            }
        }
        val embedUrl = String(
            Base64.decode(hash ?: throw IllegalStateException("No $SERVER server for $mode"), Base64.DEFAULT),
        ).trim()
        require(embedUrl.startsWith("http")) { "Invalid embed url" }
        val referer = Regex("""^(https?://[^/]*).*$""").replace(embedUrl, "$1/")
        val embedHtml = curl(embedUrl)
        val blob = Regex("""window\.__P="([^"]*)"""").find(embedHtml)?.groupValues?.get(1)
            ?: throw IllegalStateException("Embed config not found")
        val jsonText = deobfuscate(blob)
        var masterUrl: String? = null
        var subtitle: String? = null
        try {
            val cfg = JSONObject(jsonText)
            masterUrl = findM3u8(cfg)
            val subs = cfg.optJSONArray("subtitles") ?: JSONArray()
            for (i in 0 until subs.length()) {
                val s = subs.optJSONObject(i) ?: continue
                if (s.optBoolean("default") || subtitle == null) {
                    subtitle = s.optString("src").ifBlank { null }
                    if (s.optBoolean("default")) break
                }
            }
        } catch (_: Exception) {
            masterUrl = Regex(""""src":"([^"]*\.m3u8[^"]*)"""").find(jsonText)?.groupValues?.get(1)
        }
        masterUrl = masterUrl?.replace("\\/", "/")
            ?: throw IllegalStateException("No m3u8 in embed config")
        subtitle = subtitle?.replace("\\/", "/")
        return ResolvedStream(
            url = masterUrl,
            referer = referer,
            userAgent = USER_AGENT,
            subtitleUrl = subtitle,
        )
    }

    private fun findM3u8(v: Any?): String? {
        when (v) {
            is String -> return if (v.contains(".m3u8", true)) v else null
            is JSONArray -> {
                for (i in 0 until v.length()) findM3u8(v.get(i))?.let { return it }
            }
            is JSONObject -> {
                val src = v.optString("src")
                if (src.contains(".m3u8", true)) return src
                val keys = v.keys()
                while (keys.hasNext()) {
                    findM3u8(v.get(keys.next()))?.let { return it }
                }
            }
        }
        return null
    }

    private fun deobfuscate(blob: String): String {
        val buf = Base64.decode(blob, Base64.DEFAULT)
        val key = OBFUSCATION_KEY
        val out = ByteArray(buf.size)
        for (i in buf.indices) out[i] = (buf[i].toInt() xor key[i % key.size].toInt()).toByte()
        return out.toString(Charsets.UTF_8)
    }

    private fun unwrapApiHtml(body: String): String {
        var text = body
        try {
            val parts = mutableListOf<String>()
            fun walk(v: Any?) {
                when (v) {
                    is String -> parts += v
                    is JSONArray -> for (i in 0 until v.length()) walk(v.get(i))
                    is JSONObject -> {
                        val keys = v.keys()
                        while (keys.hasNext()) walk(v.get(keys.next()))
                    }
                }
            }
            walk(JSONObject(body))
            if (parts.isNotEmpty()) text = parts.joinToString("\n")
        } catch (_: Exception) {
        }
        return text.replace("\\\"", "\"").replace("\\/", "/").replace("\\", "")
    }

    private fun curl(url: String, referer: String? = null, accept: String = "*/*"): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", accept)
            .header("Accept-Language", "en-US,en;q=0.9")
            .apply { if (referer != null) header("Referer", referer) }
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (body.contains(Regex("""<title>\s*Just a moment""", RegexOption.IGNORE_CASE))) {
                throw IllegalStateException("Blocked by Cloudflare (HiAnime)")
            }
            if (!res.isSuccessful) throw IllegalStateException("HiAnime HTTP ${res.code}")
            return body
        }
    }

    private fun attr(text: String, name: String): String? =
        Regex("""$name="([^"]*)"""").find(text)?.groupValues?.get(1)

    private fun decodeEntities(s: String): String =
        s.replace("&#039;", "'").replace("&#39;", "'")
            .replace("&quot;", "\"").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&amp;", "&")

    companion object {
        private const val BASE = "https://hianime.at"
        private const val SERVER = "ZokoAnime"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        private val OBFUSCATION_KEY = "otaku-embed-v1".toByteArray(Charsets.UTF_8)
    }
}
