package com.albertoc.streamberttv.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class TmdbPaged(
    val page: Int = 1,
    val results: List<MediaItem> = emptyList(),
    @SerialName("total_pages") val totalPages: Int = 1,
)

@Serializable
data class MediaItem(
    val id: Int,
    val title: String? = null,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("media_type") val mediaType: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("origin_country") val originCountry: List<String> = emptyList(),
) {
    val displayTitle: String get() = title ?: name ?: "Untitled"
    val year: String?
        get() = (releaseDate ?: firstAirDate)?.take(4)?.takeIf { it.isNotBlank() }
    fun resolvedType(fallback: String = "movie"): String =
        mediaType?.takeIf { it == "movie" || it == "tv" } ?: fallback
}

@Serializable
data class MovieDetails(
    val id: Int,
    val title: String? = null,
    val overview: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    val runtime: Int? = null,
    val genres: List<Genre> = emptyList(),
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("origin_country") val originCountry: List<String> = emptyList(),
) {
    val displayTitle: String get() = title ?: "Untitled"
    val year: String? get() = releaseDate?.take(4)
    val isAnime: Boolean
        get() = genres.any { it.id == 16 } &&
            (originalLanguage == "ja" || originCountry.contains("JP"))
}

@Serializable
data class TvDetails(
    val id: Int,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("number_of_seasons") val numberOfSeasons: Int? = null,
    val genres: List<Genre> = emptyList(),
    val seasons: List<Season> = emptyList(),
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("origin_country") val originCountry: List<String> = emptyList(),
) {
    val displayTitle: String get() = name ?: "Untitled"
    val year: String? get() = firstAirDate?.take(4)
    val isAnime: Boolean
        get() = genres.any { it.id == 16 } &&
            (originalLanguage == "ja" || originCountry.contains("JP"))
}

@Serializable
data class Genre(val id: Int, val name: String? = null)

@Serializable
data class Season(
    @SerialName("season_number") val seasonNumber: Int,
    val name: String? = null,
    @SerialName("episode_count") val episodeCount: Int? = null,
)

@Serializable
data class SeasonDetails(
    @SerialName("season_number") val seasonNumber: Int,
    val episodes: List<Episode> = emptyList(),
)

@Serializable
data class Episode(
    val id: Int,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("episode_number") val episodeNumber: Int,
    @SerialName("season_number") val seasonNumber: Int? = null,
    @SerialName("still_path") val stillPath: String? = null,
)

data class CatalogRow(
    val id: String,
    val title: String,
    val items: List<MediaItem>,
)

@Serializable
data class LibraryEntry(
    val id: Int,
    val mediaType: String,
    val title: String,
    val posterPath: String? = null,
    val voteAverage: Double? = null,
    val year: String? = null,
    val savedAt: Long = 0L,
)

@Serializable
data class HistoryEntry(
    val id: Int,
    val mediaType: String,
    val title: String,
    val posterPath: String? = null,
    val watchedAt: Long,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeName: String? = null,
)

@Serializable
data class SavedPosition(
    val positionSec: Double,
    val durationSec: Double,
    val updatedAt: Long,
)

data class ProgressKey(
    val mediaType: String,
    val id: Int,
    val season: Int? = null,
    val episode: Int? = null,
) {
    fun storageKey(): String = when {
        mediaType == "tv" && season != null && episode != null ->
            "tv_${id}_s${season}e$episode"
        else -> "${mediaType}_$id"
    }
}
