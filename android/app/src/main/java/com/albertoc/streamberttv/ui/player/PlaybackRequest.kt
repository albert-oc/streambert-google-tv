package com.albertoc.streamberttv.ui.player

import android.content.Context
import android.content.Intent
import com.albertoc.streamberttv.data.model.ProgressKey
import com.albertoc.streamberttv.data.source.PlayerSources

/** Everything the player needs to (re)build an embed URL: source switches and next episode reuse it. */
data class PlaybackRequest(
    val mediaType: String,
    val tmdbId: Int,
    val title: String,
    val posterPath: String?,
    val season: Int?,
    val episode: Int?,
    val episodeName: String?,
    val sourceId: String,
    val subtitleLang: String,
    val anilistId: Int?,
    val preferAnime: Boolean,
    val animeAudio: String,
    val isAnime: Boolean,
    val debug: Boolean,
) {
    val isEpisode: Boolean get() = mediaType == "tv" && season != null && episode != null

    val progressKey: String get() = ProgressKey(mediaType, tmdbId, season, episode).storageKey()

    val episodeLabel: String?
        get() = if (!isEpisode) null else buildString {
            append("S$season · E$episode")
            episodeName?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
        }

    fun embedUrl(): String = PlayerSources.buildUrl(
        sourceId = sourceId,
        mediaType = mediaType,
        tmdbId = tmdbId,
        season = season,
        episode = episode,
        subtitleLang = subtitleLang.takeIf { it != "off" },
        anilistId = anilistId,
        animeAudio = animeAudio,
        preferAnimeRoute = preferAnime,
    )

    fun withSource(id: String): PlaybackRequest {
        val src = PlayerSources.byId(id)
        return copy(sourceId = src.id, preferAnime = anilistId != null && src.supportsAnime && src.animeUrl != null)
    }

    fun intent(context: Context): Intent = Intent(context, PlayerActivity::class.java).apply {
        putExtra(EXTRA_MEDIA_TYPE, mediaType)
        putExtra(EXTRA_TMDB_ID, tmdbId)
        putExtra(EXTRA_TITLE, title)
        putExtra(EXTRA_POSTER, posterPath)
        season?.let { putExtra(EXTRA_SEASON, it) }
        episode?.let { putExtra(EXTRA_EPISODE, it) }
        putExtra(EXTRA_EPISODE_NAME, episodeName)
        putExtra(EXTRA_SOURCE, sourceId)
        putExtra(EXTRA_SUBTITLE_LANG, subtitleLang)
        anilistId?.let { putExtra(EXTRA_ANILIST_ID, it) }
        putExtra(EXTRA_PREFER_ANIME, preferAnime)
        putExtra(EXTRA_ANIME_AUDIO, animeAudio)
        putExtra(EXTRA_IS_ANIME, isAnime)
        putExtra(EXTRA_PLAYER_DEBUG, debug)
    }

    companion object {
        private const val EXTRA_MEDIA_TYPE = "mediaType"
        private const val EXTRA_TMDB_ID = "tmdbId"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_POSTER = "poster"
        private const val EXTRA_SEASON = "season"
        private const val EXTRA_EPISODE = "episode"
        private const val EXTRA_EPISODE_NAME = "episodeName"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_SUBTITLE_LANG = "subtitleLang"
        private const val EXTRA_ANILIST_ID = "anilistId"
        private const val EXTRA_PREFER_ANIME = "preferAnime"
        private const val EXTRA_ANIME_AUDIO = "animeAudio"
        private const val EXTRA_IS_ANIME = "isAnime"
        private const val EXTRA_PLAYER_DEBUG = "playerDebug"

        fun fromIntent(intent: Intent): PlaybackRequest? {
            val tmdbId = intent.getIntExtra(EXTRA_TMDB_ID, -1).takeIf { it > 0 } ?: return null
            return PlaybackRequest(
                mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: "movie",
                tmdbId = tmdbId,
                title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                posterPath = intent.getStringExtra(EXTRA_POSTER),
                season = intent.getIntExtra(EXTRA_SEASON, -1).takeIf { it >= 0 },
                episode = intent.getIntExtra(EXTRA_EPISODE, -1).takeIf { it >= 0 },
                episodeName = intent.getStringExtra(EXTRA_EPISODE_NAME),
                sourceId = intent.getStringExtra(EXTRA_SOURCE) ?: "viddrift",
                subtitleLang = intent.getStringExtra(EXTRA_SUBTITLE_LANG) ?: "en",
                anilistId = intent.getIntExtra(EXTRA_ANILIST_ID, -1).takeIf { it > 0 },
                preferAnime = intent.getBooleanExtra(EXTRA_PREFER_ANIME, false),
                animeAudio = intent.getStringExtra(EXTRA_ANIME_AUDIO) ?: "sub",
                isAnime = intent.getBooleanExtra(EXTRA_IS_ANIME, false),
                debug = intent.getBooleanExtra(EXTRA_PLAYER_DEBUG, false),
            )
        }
    }
}
