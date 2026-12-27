package com.albertoc.streamberttv.data.source

data class PlayerSource(
    val id: String,
    val label: String,
    val note: String? = null,
    val supportsAnime: Boolean = false,
    /** Anime-only source (desktop's `tag: "ANIME"`). */
    val animeOnly: Boolean = false,
    /** The stream URL is resolved by the app instead of loading an embed page (desktop's `async`). */
    val async: Boolean = false,
    val movieUrl: (Int) -> String,
    val tvUrl: (Int, Int, Int) -> String,
    val animeUrl: ((Int, Int, String) -> String)? = null,
    val langParam: String? = null,
    val params: Map<String, String> = emptyMap(),
)

object PlayerSources {
    val all: List<PlayerSource> = listOf(
        PlayerSource(
            id = "vidsrc",
            label = "VidSrc",
            note = "Best as Web player",
            langParam = "ds_lang",
            params = mapOf("autoplay" to "1"),
            movieUrl = { id -> "https://vsembed.su/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vsembed.su/embed/tv/$id/$s/$e" },
        ),
        PlayerSource(
            id = "vidfast",
            label = "Vidfast",
            langParam = "sub",
            params = mapOf("autoPlay" to "true", "poster" to "true", "title" to "true", "pip" to "hide"),
            movieUrl = { id -> "https://vidfast.vc/movie/$id" },
            tvUrl = { id, s, e -> "https://vidfast.vc/tv/$id/$s/$e" },
        ),
        PlayerSource(
            id = "vidlove",
            label = "Vidlove",
            params = mapOf(
                "autoplay" to "true",
                "autonext" to "false",
                "tour" to "true",
                "showNextEpisode" to "false",
                "hideautonext" to "true",
                "hidenextbutton" to "true",
            ),
            movieUrl = { id -> "https://player.vidlove.cc/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://player.vidlove.cc/embed/tv/$id/$s/$e" },
        ),
        PlayerSource(
            id = "aether",
            label = "Aether",
            note = "Multi Lang",
            movieUrl = { id -> "https://aether.ist/media/tmdb-movie-$id" },
            tvUrl = { id, s, e -> "https://aether.ist/media/tmdb-tv-$id/$s/$e" },
        ),
        PlayerSource(
            id = "viddrift",
            label = "Vidrift",
            note = "Multi Lang, Anime",
            langParam = "sub",
            params = mapOf("title" to "true", "hide" to "next,episodes,cast"),
            movieUrl = { id -> "https://embed.vidrift.net/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://embed.vidrift.net/embed/tv/$id/$s/$e" },
        ),
        PlayerSource(
            id = "vidnest",
            label = "Vidnest",
            note = "Anime",
            supportsAnime = true,
            movieUrl = { id -> "https://vidnest.fun/movie/$id" },
            tvUrl = { id, s, e -> "https://vidnest.fun/tv/$id/$s/$e" },
            animeUrl = { anilistId, ep, lang -> "https://vidnest.fun/anime/$anilistId/$ep/$lang" },
        ),
        PlayerSource(
            id = "frembed",
            label = "Frembed",
            note = "FR",
            movieUrl = { id -> "https://frembed.uno/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://frembed.uno/embed/serie/$id?sa=$s&epi=$e" },
        ),
        PlayerSource(
            id = HiAnime.SOURCE_ID,
            label = "HiAnime",
            note = "Anime, sub/dub",
            animeOnly = true,
            async = true,
            movieUrl = { "https://hianime.at" },
            tvUrl = { _, _, _ -> "https://hianime.at" },
        ),
    )

    const val NON_ANIME_DEFAULT = "viddrift"
    const val ANIME_DEFAULT = HiAnime.SOURCE_ID

    fun byId(id: String): PlayerSource = all.find { it.id == id } ?: all.first { it.id == NON_ANIME_DEFAULT }

    fun isAnimeCapable(id: String?): Boolean = all.find { it.id == id }?.let { it.animeOnly || it.supportsAnime } ?: false

    fun isAnimeOnly(id: String?): Boolean = all.find { it.id == id }?.animeOnly ?: false

    /** Source to use for a title, following desktop's switch between anime and non-anime pages. */
    fun forTitle(savedId: String, isAnime: Boolean): String = when {
        isAnime -> if (isAnimeCapable(savedId)) savedId else ANIME_DEFAULT
        isAnimeOnly(savedId) -> NON_ANIME_DEFAULT
        else -> byId(savedId).id
    }

    /** Next non-async source after [currentId] in list order; the first one when [currentId] is async. */
    fun nextNonAsync(currentId: String): String? {
        val candidates = all.filter { !it.async }
        if (candidates.isEmpty()) return null
        val index = candidates.indexOfFirst { it.id == currentId }
        return if (index < 0) candidates.first().id else candidates[(index + 1) % candidates.size].id
    }

    fun buildUrl(
        sourceId: String,
        mediaType: String,
        tmdbId: Int,
        season: Int? = null,
        episode: Int? = null,
        subtitleLang: String? = null,
        anilistId: Int? = null,
        animeAudio: String = "sub",
        preferAnimeRoute: Boolean = false,
    ): String {
        val src = byId(sourceId)
        val base = when {
            preferAnimeRoute && anilistId != null && src.animeUrl != null && episode != null ->
                src.animeUrl.invoke(anilistId, episode, animeAudio)
            mediaType == "tv" && season != null && episode != null ->
                src.tvUrl(tmdbId, season, episode)
            else -> src.movieUrl(tmdbId)
        }
        val params = linkedMapOf<String, String>()
        params.putAll(src.params)
        if (src.langParam != null && !subtitleLang.isNullOrBlank()) {
            params[src.langParam] = subtitleLang
        }
        if (params.isEmpty()) return base
        val joiner = if (base.contains("?")) "&" else "?"
        return base + joiner + params.entries.joinToString("&") { "${it.key}=${it.value}" }
    }
}
