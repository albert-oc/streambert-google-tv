package com.albertoc.streamberttv.data.source

import android.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * HiAnime episode resolver, ported from desktop Streambert's src/ipc/hianime.js
 * (itself the ani-cli scraping method):
 *   1. GET /search?keyword=…                     → HTML, parse <h3 class="film-name">
 *   2. GET /api/theme/episode/list/{numericId}    → episode list (data-id / data-number)
 *   3. GET /api/theme/episode/servers?episodeId=… → server list, pick "ZokoAnime"
 *   4. data-hash is base64(embed url); the embed page ships `window.__P="<blob>"`
 *   5. blob = base64(json XOR "otaku-embed-v1") → { src: "<master.m3u8>", subtitles: [...] }
 *   6. the stream host wants the embed origin as Referer
 */
object HiAnime {
    const val SOURCE_ID = "hianime"
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private const val BASE_URL = "https://hianime.at"
    private const val SERVER_NAME = "ZokoAnime"
    private const val MAX_TEXT_BYTES = 5L * 1024 * 1024
    private const val MAX_REDIRECTS = 8
    private const val SHOW_LOOKUP_TTL = 30 * 60 * 1000L
    private const val EPISODE_CACHE_TTL = 10 * 60 * 1000L
    private val OBFUSCATION_KEY = "otaku-embed-v1".toByteArray()

    enum class Stage { Search, Episodes, Stream }

    data class Show(val id: String, val title: String, val jname: String?)

    data class Stream(
        val masterUrl: String,
        val referer: String,
        val subtitleUrl: String?,
        val subtitleLabel: String?,
        val malId: Int?,
        val episodeNumber: Int,
        val matchedTitle: String,
    )

    private data class SeasonTitle(
        val title: String,
        val romaji: String?,
        val episodes: Int?,
        val nextTitle: String?,
        val nextRomaji: String?,
    )

    private data class Episode(val epId: String, val number: String)

    private data class Cached<T>(val at: Long, val value: T)

    private val json = Json { ignoreUnknownKeys = true }
    private val showCache = LinkedHashMap<String, Cached<Show>>()
    private val episodeCache = HashMap<String, Cached<List<Episode>>>()

    /** Redirects are followed by [open] so every hop goes through the public-address check. */
    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(PublicDns)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    // region Network guard

    /** URLs come from a third-party site, so they must never reach loopback or private networks. */
    private object PublicDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (hostname == "localhost" || hostname.endsWith(".localhost")) throw UnknownHostException("Blocked address")
            val all = Dns.SYSTEM.lookup(hostname)
            if (all.isEmpty() || all.any { isPrivate(it) }) throw UnknownHostException("Blocked address")
            return all
        }
    }

    private fun isPrivate(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return true
        val b = address.address
        return when (address) {
            is Inet4Address -> {
                val a0 = b[0].toInt() and 0xFF
                val a1 = b[1].toInt() and 0xFF
                a0 == 0 || (a0 == 100 && a1 in 64..127) || a0 >= 224
            }
            is Inet6Address -> (b[0].toInt() and 0xFE) == 0xFC
            else -> true
        }
    }

    private fun checkUrl(url: HttpUrl) {
        if (url.scheme != "https" && url.scheme != "http") throw IOException("Blocked protocol")
        val host = url.host
        val literal = host.contains(':') || host.all { it.isDigit() || it == '.' }
        if (literal && isPrivate(InetAddress.getByName(host))) throw IOException("Blocked address")
    }

    fun isPublicHttpUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return runCatching { checkUrl(parsed) }.isSuccess
    }

    /** Executes [request], following redirects manually and refusing private targets at each hop. */
    fun open(request: Request, hops: Int = 0): Response {
        checkUrl(request.url)
        val res = client.newCall(request).execute()
        if (res.isRedirect) {
            val location = res.header("Location")
            res.close()
            if (hops >= MAX_REDIRECTS) throw IOException("Too many redirects")
            val next = location?.let { request.url.resolve(it) } ?: throw IOException("Bad redirect")
            return open(request.newBuilder().url(next).build(), hops + 1)
        }
        return res
    }

    fun readLimitedText(body: ResponseBody): String {
        if (body.contentLength() > MAX_TEXT_BYTES) throw IOException("Response too large")
        val source = body.source()
        source.request(MAX_TEXT_BYTES + 1)
        if (source.buffer.size > MAX_TEXT_BYTES) throw IOException("Response too large")
        return source.buffer.readUtf8()
    }

    private class Page(val body: String, val url: HttpUrl)

    private fun get(url: String, referer: String? = null, accept: String = "*/*"): Page {
        val parsed = url.toHttpUrlOrNull() ?: throw IOException("Invalid url")
        val request = Request.Builder()
            .url(parsed)
            .header("User-Agent", USER_AGENT)
            .header("Accept", accept)
            .header("Accept-Language", "en-US,en;q=0.9")
            .apply { referer?.let { header("Referer", it) } }
            .build()
        open(request).use { res ->
            val text = res.body?.let { readLimitedText(it) }.orEmpty()
            if (Regex("<title>\\s*Just a moment", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                throw IOException("Blocked by Cloudflare (HiAnime)")
            }
            if (!res.isSuccessful) throw IOException("Request failed: HTTP ${res.code}")
            return Page(text, res.request.url)
        }
    }

    // endregion

    // region Parsing helpers

    private fun decodeEntities(s: String): String = s
        .replace(Regex("&#0?39;"), "'")
        .replace("&quot;", "\"")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")

    /** The theme API wraps its HTML in JSON (escaped quotes/slashes); return plain HTML either way. */
    private fun unwrapApiHtml(body: String): String {
        var text = body
        runCatching {
            val parts = mutableListOf<String>()
            fun walk(v: JsonElement) {
                when (v) {
                    is JsonPrimitive -> if (v.isString) parts += v.content
                    is JsonArray -> v.forEach(::walk)
                    is JsonObject -> v.values.forEach(::walk)
                }
            }
            walk(json.parseToJsonElement(body))
            if (parts.isNotEmpty()) text = parts.joinToString("\n")
        }
        return text.replace("\\\"", "\"").replace("\\/", "/").replace("\\", "")
    }

    private fun attr(tag: String, name: String): String? =
        Regex("$name=\"([^\"]*)\"").find(tag)?.groupValues?.get(1)

    private fun deobfuscate(blob: String): String {
        val buf = Base64.decode(blob, Base64.DEFAULT)
        for (i in buf.indices) buf[i] = (buf[i].toInt() xor OBFUSCATION_KEY[i % OBFUSCATION_KEY.size].toInt()).toByte()
        return String(buf, Charsets.UTF_8)
    }

    private fun sanitizeTitle(t: String): String = t
        .replace(Regex("['’`´]"), "")
        .replace(Regex("[:!.]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun normalizeTitle(t: String?): String =
        t.orEmpty().lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun origin(url: HttpUrl): String =
        if (url.port == HttpUrl.defaultPort(url.scheme)) "${url.scheme}://${url.host}" else "${url.scheme}://${url.host}:${url.port}"

    // endregion

    // region Scraping

    @Volatile
    private var baseUrl = BASE_URL

    private fun search(query: String): List<Show> {
        val q = URLEncoder.encode(query, "UTF-8")
        val page = get("$BASE_URL/search?keyword=$q", accept = "text/html")
        baseUrl = origin(page.url)
        val main = page.body.split("id=\"main-sidebar\"").first()
        return Regex("<h3 class=\"film-name\">([\\s\\S]*?)</h3>").findAll(main).mapNotNull { m ->
            val anchor = Regex("<a\\s+([^>]*)>").find(m.groupValues[1])?.groupValues?.get(1) ?: return@mapNotNull null
            val href = attr(anchor, "href") ?: return@mapNotNull null
            val title = attr(anchor, "title") ?: return@mapNotNull null
            val id = href.substringBefore('?').trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            Show(id, decodeEntities(title), attr(anchor, "data-jname")?.let(::decodeEntities))
        }.toList()
    }

    private fun episodes(showId: String): List<Episode> {
        val numericId = showId.substringAfterLast('-')
        if (!numericId.all { it.isDigit() } || numericId.isEmpty()) throw IOException("Invalid show id")
        val html = unwrapApiHtml(get("$baseUrl/api/theme/episode/list/$numericId", referer = "$baseUrl/").body)
        return html.split("ep-item").drop(1).mapNotNull { chunk ->
            val number = attr(chunk, "data-number")
            val epId = attr(chunk, "data-id")
            // ids from other providers have the same shape → check the slug in the link
            if (number == null || epId == null || !epId.all { it.isDigit() }) return@mapNotNull null
            if (!chunk.contains("/watch/$showId?ep=")) return@mapNotNull null
            Episode(epId, number)
        }
    }

    private class EmbedConfig(val masterUrl: String, val subtitleUrl: String?, val subtitleLabel: String?)

    private fun stream(epId: String, mode: String): Triple<String, Int?, EmbedConfig> {
        val html = unwrapApiHtml(get("$baseUrl/api/theme/episode/servers?episodeId=$epId", referer = "$baseUrl/").body)
        // only the ZokoAnime embed is understood by deobfuscate()
        val hash = html.split("server-item").drop(1).firstNotNullOfOrNull { chunk ->
            if (attr(chunk, "data-type") == mode && attr(chunk, "data-server-name") == SERVER_NAME) attr(chunk, "data-hash") else null
        } ?: throw IOException("No $SERVER_NAME server for $mode")

        val embedUrl = String(Base64.decode(hash, Base64.DEFAULT), Charsets.UTF_8).trim()
        val embed = embedUrl.toHttpUrlOrNull() ?: throw IOException("Invalid embed url")
        val referer = origin(embed) + "/"
        val malId = Regex("/mal/(\\d+)/").find(embedUrl)?.groupValues?.get(1)?.toIntOrNull()

        val embedHtml = get(embedUrl).body
        val blob = Regex("window\\.__P=\"([^\"]*)\"").find(embedHtml)?.groupValues?.get(1)
            ?: throw IOException("Embed config not found")
        return Triple(referer, malId, parseEmbedConfig(deobfuscate(blob)))
    }

    private fun parseEmbedConfig(text: String): EmbedConfig {
        var master: String? = null
        var subUrl: String? = null
        var subLabel: String? = null
        runCatching {
            val cfg = json.parseToJsonElement(text)
            fun findM3u8(v: JsonElement): String? = when (v) {
                is JsonPrimitive -> v.contentOrNull?.takeIf { v.isString && Regex("\\.m3u8", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                is JsonArray -> v.firstNotNullOfOrNull(::findM3u8)
                is JsonObject -> (v["src"] as? JsonPrimitive)?.contentOrNull
                    ?.takeIf { Regex("\\.m3u8", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                    ?: v.values.firstNotNullOfOrNull(::findM3u8)
            }
            master = findM3u8(cfg)
            val subs = (cfg as? JsonObject)?.get("subtitles") as? JsonArray
            val def = subs?.mapNotNull { it as? JsonObject }
                ?.firstOrNull { (it["default"] as? JsonPrimitive)?.booleanOrNull == true }
            subUrl = (def?.get("src") as? JsonPrimitive)?.contentOrNull
            subLabel = (def?.get("label") as? JsonPrimitive)?.contentOrNull
        }.onFailure {
            master = Regex("\"src\":\"([^\"]*\\.m3u8[^\"]*)\"").find(text)?.groupValues?.get(1)
            subUrl = text.split(Regex("\\},\\s*\\{"))
                .firstOrNull { it.contains("\"default\":true") && it.contains("\"src\":\"") }
                ?.let { Regex("\"src\":\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
        }
        val url = master?.replace("\\/", "/") ?: throw IOException("No m3u8 source in embed config")
        return EmbedConfig(url, subUrl?.replace("\\/", "/"), subLabel)
    }

    // endregion

    // region AniList: season titles for S2+

    private fun anilistSeasonTitle(baseTitle: String, seasonNumber: Int): SeasonTitle {
        val fallback = SeasonTitle(baseTitle, null, null, null, null)
        return runCatching {
            val query = "query(\$search:String){Media(search:\$search,type:ANIME,sort:SEARCH_MATCH){title{english romaji}episodes " +
                "relations{edges{relationType node{type format title{english romaji}episodes startDate{year}seasonYear}}}}}"
            val payload = buildJsonObject {
                put("query", query)
                put("variables", buildJsonObject { put("search", baseTitle) })
            }.toString()
            val req = Request.Builder()
                .url("https://graphql.anilist.co/")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .header("Accept", "application/json")
                .build()
            val body = client.newCall(req).execute().use { it.body?.string().orEmpty() }
            val media = json.parseToJsonElement(body).jsonObject["data"]?.jsonObject?.get("Media") as? JsonObject
                ?: return fallback

            fun title(node: JsonObject?, key: String) =
                (node?.get("title") as? JsonObject)?.get(key)?.let { it as? JsonPrimitive }?.contentOrNull
            fun displayTitle(node: JsonObject?) = title(node, "english") ?: title(node, "romaji")
            fun episodesOf(node: JsonObject?) = (node?.get("episodes") as? JsonPrimitive)?.intOrNull

            val s1Romaji = title(media, "romaji")
            val sequels = ((media["relations"] as? JsonObject)?.get("edges") as? JsonArray).orEmpty()
                .mapNotNull { it as? JsonObject }
                .filter { e ->
                    val node = e["node"] as? JsonObject ?: return@filter false
                    e["relationType"]?.jsonPrimitive?.contentOrNull == "SEQUEL" &&
                        node["type"]?.jsonPrimitive?.contentOrNull == "ANIME" &&
                        node["format"]?.jsonPrimitive?.contentOrNull in setOf("TV", "TV_SHORT")
                }
                .map { it["node"] as JsonObject }
                .sortedBy { node ->
                    ((node["startDate"] as? JsonObject)?.get("year") as? JsonPrimitive)?.intOrNull
                        ?: (node["seasonYear"] as? JsonPrimitive)?.intOrNull ?: 9999
                }

            if (seasonNumber <= 1) {
                val next = sequels.getOrNull(0)
                return SeasonTitle(
                    title = title(media, "english") ?: baseTitle,
                    romaji = s1Romaji,
                    episodes = episodesOf(media),
                    nextTitle = displayTitle(next),
                    nextRomaji = title(next, "romaji"),
                )
            }
            val target = sequels.getOrNull(seasonNumber - 2) ?: return fallback.copy(romaji = s1Romaji)
            val next = sequels.getOrNull(seasonNumber - 1)
            SeasonTitle(
                title = displayTitle(target) ?: baseTitle,
                romaji = title(target, "romaji") ?: s1Romaji,
                episodes = episodesOf(target),
                nextTitle = displayTitle(next),
                nextRomaji = title(next, "romaji"),
            )
        }.getOrDefault(fallback)
    }

    // endregion

    // region Resolution

    /** Prefers an exact (normalized) title match over the first search hit; results are cached. */
    private fun findShow(candidates: List<String>): Show? {
        val seen = LinkedHashSet<String>()
        val unique = candidates.filter { c ->
            val n = normalizeTitle(c)
            n.isNotEmpty() && seen.add(n)
        }
        val cacheKey = seen.joinToString("|")
        synchronized(showCache) {
            showCache[cacheKey]?.takeIf { System.currentTimeMillis() - it.at < SHOW_LOOKUP_TTL }?.let { return it.value }
        }
        var fallback: Show? = null
        var found: Show? = null
        for (candidate in unique) {
            val results = try {
                search(candidate)
            } catch (e: IOException) {
                if (e.message?.contains("Cloudflare", ignoreCase = true) == true) throw e
                continue
            }
            if (results.isEmpty()) continue
            found = results.firstOrNull { r ->
                normalizeTitle(r.title) in seen || (r.jname != null && normalizeTitle(r.jname) in seen)
            }
            if (found != null) break
            if (fallback == null) fallback = results.first()
        }
        val show = found ?: fallback
        if (show != null) synchronized(showCache) {
            if (showCache.size > 200) showCache.remove(showCache.keys.first())
            showCache[cacheKey] = Cached(System.currentTimeMillis(), show)
        }
        return show
    }

    private fun cachedEpisodes(showId: String): List<Episode> {
        synchronized(episodeCache) {
            episodeCache[showId]?.takeIf { System.currentTimeMillis() - it.at < EPISODE_CACHE_TTL }?.let { return it.value }
        }
        val list = episodes(showId)
        if (list.isNotEmpty()) synchronized(episodeCache) { episodeCache[showId] = Cached(System.currentTimeMillis(), list) }
        return list
    }

    /** Blocking; call off the main thread. Throws with a short reason when HiAnime can't play it. */
    fun resolve(
        title: String,
        isMovie: Boolean,
        seasonNumber: Int,
        episodeNumber: Int,
        mode: String,
        onStage: (Stage) -> Unit = {},
    ): Stream {
        require(title.isNotBlank()) { "Missing title" }
        val translation = if (mode == "dub") "dub" else "sub"
        onStage(Stage.Search)

        // S2+ have their own HiAnime entry
        val season = if (isMovie) SeasonTitle(title, null, null, null, null) else anilistSeasonTitle(title, seasonNumber)
        var searchTitle = season.title
        var wantedEpisode = episodeNumber
        if (!isMovie && season.episodes != null && episodeNumber > season.episodes && season.nextTitle != null) {
            wantedEpisode = episodeNumber - season.episodes
            searchTitle = season.nextTitle
        }

        val candidates = buildList {
            add(searchTitle)
            add(sanitizeTitle(searchTitle))
            if (season.romaji != null && searchTitle == season.title) add(season.romaji)
            if (season.nextRomaji != null && searchTitle == season.nextTitle) add(season.nextRomaji)
            add(title)
            add(sanitizeTitle(title))
        }.filter { it.isNotBlank() }.distinct()

        val show = findShow(candidates) ?: throw IOException("No results for: $searchTitle")

        onStage(Stage.Episodes)
        val list = cachedEpisodes(show.id)
        if (list.isEmpty()) throw IOException("No episodes found for: ${show.title}")
        val wanted = if (isMovie) "1" else wantedEpisode.toString()
        val episode = list.firstOrNull { it.number == wanted }
            ?: list.firstOrNull { it.number.toDoubleOrNull() == wanted.toDouble() }
            ?: (if (isMovie) list.first() else null)
            ?: throw IOException("Episode $wanted not found")

        onStage(Stage.Stream)
        val (referer, malId, cfg) = stream(episode.epId, translation)
        return Stream(
            masterUrl = cfg.masterUrl,
            referer = referer,
            subtitleUrl = cfg.subtitleUrl?.takeIf { isPublicHttpUrl(it) },
            subtitleLabel = cfg.subtitleLabel,
            malId = malId,
            episodeNumber = episode.number.toDoubleOrNull()?.toInt() ?: wantedEpisode,
            matchedTitle = show.title,
        )
    }

    // endregion
}
