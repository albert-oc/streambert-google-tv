package com.albertoc.streamberttv.data.tmdb

import com.albertoc.streamberttv.data.local.AppSettings
import com.albertoc.streamberttv.data.model.CatalogRow
import com.albertoc.streamberttv.data.model.MediaItem
import com.albertoc.streamberttv.data.model.MovieDetails
import com.albertoc.streamberttv.data.model.SeasonDetails
import com.albertoc.streamberttv.data.model.TmdbPaged
import com.albertoc.streamberttv.data.model.TvDetails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class TmdbRepository(private val settings: AppSettings) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun homeRows(): List<CatalogRow> = coroutineScope {
        val trendingMovies = async { fetchPaged("/trending/movie/week") }
        val trendingTv = async { fetchPaged("/trending/tv/week") }
        val topMovies = async { fetchPaged("/movie/top_rated") }
        val topTv = async { fetchPaged("/tv/top_rated") }
        listOf(
            CatalogRow("tr_movie", "Trending Movies", trendingMovies.await()),
            CatalogRow("tr_tv", "Trending Series", trendingTv.await()),
            CatalogRow("top_movie", "Top Rated Movies", topMovies.await()),
            CatalogRow("top_tv", "Top Rated Series", topTv.await()),
        )
    }

    suspend fun search(query: String): List<MediaItem> {
        if (query.isBlank()) return emptyList()
        val page = fetchPage("/search/multi?query=${java.net.URLEncoder.encode(query, "UTF-8")}")
        return page.results.filter { it.mediaType == "movie" || it.mediaType == "tv" }
    }

    suspend fun movie(id: Int): MovieDetails = get("/movie/$id")
    suspend fun tv(id: Int): TvDetails = get("/tv/$id")
    suspend fun season(id: Int, season: Int): SeasonDetails = get("/tv/$id/season/$season")

    suspend fun recommendations(type: String, id: Int): List<MediaItem> {
        val primary = runCatching { fetchPaged("/$type/$id/recommendations") }.getOrDefault(emptyList())
        if (primary.isNotEmpty()) return primary
        return runCatching { fetchPaged("/$type/$id/similar") }.getOrDefault(emptyList())
    }

    private suspend inline fun <reified T> get(path: String): T = withContext(Dispatchers.IO) {
        val body = request(path)
        json.decodeFromString<T>(body)
    }

    private suspend fun fetchPaged(path: String): List<MediaItem> = fetchPage(path).results

    private suspend fun fetchPage(path: String): TmdbPaged = withContext(Dispatchers.IO) {
        json.decodeFromString(request(path))
    }

    private suspend fun request(path: String): String {
        val apiKey = settings.getApiKey()
        require(apiKey.isNotBlank()) { "TMDB API token missing. Open Settings and paste your Read Access Token." }
        val lang = settings.getTmdbLang()
        val sep = if (path.contains("?")) "&" else "?"
        val url = "$BASE$path${sep}language=$lang"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IllegalStateException("TMDB ${res.code}: ${body.take(180)}")
            }
            return body
        }
    }

    companion object {
        const val BASE = "https://api.themoviedb.org/3"
        const val IMG = "https://image.tmdb.org/t/p"

        fun poster(path: String?, size: String = "w500"): String? =
            path?.let { "$IMG/$size$it" }

        fun backdrop(path: String?, size: String = "w780"): String? =
            path?.let { "$IMG/$size$it" }
    }
}
