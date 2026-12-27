package com.albertoc.streamberttv.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.albertoc.streamberttv.data.model.HistoryEntry
import com.albertoc.streamberttv.data.model.LibraryEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.dataStore by preferencesDataStore("streambert_tv")

class AppSettings(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private object Keys {
        val ApiKey = stringPreferencesKey("apikey")
        val TmdbLang = stringPreferencesKey("tmdbLang")
        val PlayerSource = stringPreferencesKey("playerSource")
        val SubtitleLang = stringPreferencesKey("subtitleLang")
        val AnimeAudio = stringPreferencesKey("animeAudio") // sub | dub
        val PreferredQuality = stringPreferencesKey("preferredQuality") // auto|1080|720|480
        val PlayerMode = stringPreferencesKey("playerMode") // auto|exo|web
        val PlayerDebug = booleanPreferencesKey("playerDebug")
        val Library = stringPreferencesKey("library")
        val History = stringPreferencesKey("history")
        val Progress = stringPreferencesKey("progress")
    }

    val apiKey: Flow<String> = context.dataStore.data.map { it[Keys.ApiKey].orEmpty() }
    val tmdbLang: Flow<String> = context.dataStore.data.map { it[Keys.TmdbLang] ?: "en-US" }
    val playerSource: Flow<String> = context.dataStore.data.map { it[Keys.PlayerSource] ?: "viddrift" }
    val subtitleLang: Flow<String> = context.dataStore.data.map { it[Keys.SubtitleLang] ?: "en" }
    val animeAudio: Flow<String> = context.dataStore.data.map { it[Keys.AnimeAudio] ?: "sub" }
    val preferredQuality: Flow<String> = context.dataStore.data.map { it[Keys.PreferredQuality] ?: "auto" }
    /**
     * Default matches desktop Streambert: provider embed in a browser view.
     * - web: embed WebView (recommended)
     * - auto: same as web for embeds; HiAnime may use native HLS
     * - exo: native ExoPlayer only (experimental on TV)
     */
    val playerMode: Flow<String> = context.dataStore.data.map { it[Keys.PlayerMode] ?: "web" }
    val playerDebug: Flow<Boolean> = context.dataStore.data.map { it[Keys.PlayerDebug] ?: false }

    val library: Flow<List<LibraryEntry>> = context.dataStore.data.map { prefs ->
        prefs[Keys.Library]?.let { runCatching { json.decodeFromString<List<LibraryEntry>>(it) }.getOrNull() }
            ?: emptyList()
    }

    val history: Flow<List<HistoryEntry>> = context.dataStore.data.map { prefs ->
        prefs[Keys.History]?.let { runCatching { json.decodeFromString<List<HistoryEntry>>(it) }.getOrNull() }
            ?: emptyList()
    }

    suspend fun getApiKey(): String = apiKey.first()
    suspend fun getTmdbLang(): String = tmdbLang.first()
    suspend fun getPlayerSource(): String = playerSource.first()
    suspend fun getSubtitleLang(): String = subtitleLang.first()
    suspend fun getAnimeAudio(): String = animeAudio.first()
    suspend fun getPreferredQuality(): String = preferredQuality.first()
    suspend fun getPlayerMode(): String = playerMode.first()
    suspend fun getPlayerDebug(): Boolean = playerDebug.first()

    suspend fun setApiKey(value: String) {
        context.dataStore.edit { it[Keys.ApiKey] = value.trim() }
    }

    suspend fun setTmdbLang(value: String) {
        context.dataStore.edit { it[Keys.TmdbLang] = value }
    }

    suspend fun setPlayerSource(value: String) {
        context.dataStore.edit { it[Keys.PlayerSource] = value }
    }

    suspend fun setSubtitleLang(value: String) {
        context.dataStore.edit { it[Keys.SubtitleLang] = value }
    }

    suspend fun setAnimeAudio(value: String) {
        context.dataStore.edit { it[Keys.AnimeAudio] = value }
    }

    suspend fun setPreferredQuality(value: String) {
        context.dataStore.edit { it[Keys.PreferredQuality] = value }
    }

    suspend fun setPlayerMode(value: String) {
        context.dataStore.edit { it[Keys.PlayerMode] = value }
    }

    suspend fun setPlayerDebug(value: Boolean) {
        context.dataStore.edit { it[Keys.PlayerDebug] = value }
    }

    suspend fun toggleLibrary(entry: LibraryEntry): Boolean {
        val current = library.first().toMutableList()
        val keyMatch = { e: LibraryEntry -> e.id == entry.id && e.mediaType == entry.mediaType }
        val exists = current.any(keyMatch)
        if (exists) current.removeAll(keyMatch) else current.add(0, entry)
        context.dataStore.edit { it[Keys.Library] = json.encodeToString(current) }
        return !exists
    }

    suspend fun isInLibrary(id: Int, mediaType: String): Boolean =
        library.first().any { it.id == id && it.mediaType == mediaType }

    suspend fun addHistory(entry: HistoryEntry) {
        val current = history.first().toMutableList()
        current.removeAll { it.id == entry.id && it.mediaType == entry.mediaType && it.season == entry.season && it.episode == entry.episode }
        current.add(0, entry)
        context.dataStore.edit { it[Keys.History] = json.encodeToString(current.take(100)) }
    }

    suspend fun removeHistory(entry: HistoryEntry) {
        val current = history.first().toMutableList()
        current.removeAll { it.id == entry.id && it.mediaType == entry.mediaType && it.season == entry.season && it.episode == entry.episode }
        context.dataStore.edit { it[Keys.History] = json.encodeToString(current) }
    }

    suspend fun setProgress(key: String, percent: Int) {
        val map = progressMap()
        map[key] = percent.coerceIn(0, 100)
        context.dataStore.edit { it[Keys.Progress] = json.encodeToString(map) }
    }

    suspend fun getProgress(key: String): Int = progressMap()[key] ?: 0

    private suspend fun progressMap(): MutableMap<String, Int> {
        val raw = context.dataStore.data.first()[Keys.Progress] ?: return mutableMapOf()
        return runCatching { json.decodeFromString<Map<String, Int>>(raw).toMutableMap() }
            .getOrElse { mutableMapOf() }
    }
}
