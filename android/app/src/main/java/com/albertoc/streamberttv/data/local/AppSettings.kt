package com.albertoc.streamberttv.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.albertoc.streamberttv.data.model.HistoryEntry
import com.albertoc.streamberttv.data.model.LibraryEntry
import com.albertoc.streamberttv.data.model.SavedPosition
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
        val PlayerDebug = booleanPreferencesKey("playerDebug")
        val Library = stringPreferencesKey("library")
        val History = stringPreferencesKey("history")
        val Positions = stringPreferencesKey("positions")
        val SourceFailover = stringPreferencesKey("sourceFailoverCache")
    }

    val apiKey: Flow<String> = context.dataStore.data.map { it[Keys.ApiKey].orEmpty() }
    val tmdbLang: Flow<String> = context.dataStore.data.map { it[Keys.TmdbLang] ?: "en-US" }
    val playerSource: Flow<String> = context.dataStore.data.map { it[Keys.PlayerSource] ?: "viddrift" }
    val subtitleLang: Flow<String> = context.dataStore.data.map { it[Keys.SubtitleLang] ?: "en" }
    val animeAudio: Flow<String> = context.dataStore.data.map { it[Keys.AnimeAudio] ?: "sub" }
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

    suspend fun getPosition(key: String): SavedPosition? = positionMap()[key]

    suspend fun setPosition(key: String, position: SavedPosition) {
        val map = positionMap()
        map[key] = position
        val kept = map.entries.sortedByDescending { it.value.updatedAt }.take(200).associate { it.key to it.value }
        context.dataStore.edit { it[Keys.Positions] = json.encodeToString(kept) }
    }

    suspend fun clearPosition(key: String) {
        val map = positionMap()
        if (map.remove(key) == null) return
        context.dataStore.edit { it[Keys.Positions] = json.encodeToString(map.toMap()) }
    }

    /** Source that worked when HiAnime lacked this episode, keyed by episode and sub/dub. */
    suspend fun getFailoverSource(key: String): String? = failoverMap()[key]

    suspend fun setFailoverSource(key: String, sourceId: String) {
        val map = failoverMap()
        map.remove(key)
        map[key] = sourceId
        val kept = map.entries.toList().takeLast(200).associate { it.key to it.value }
        context.dataStore.edit { it[Keys.SourceFailover] = json.encodeToString(kept) }
    }

    suspend fun clearFailoverSource(key: String) {
        val map = failoverMap()
        if (map.remove(key) == null) return
        context.dataStore.edit { it[Keys.SourceFailover] = json.encodeToString(map.toMap()) }
    }

    private suspend fun failoverMap(): LinkedHashMap<String, String> {
        val raw = context.dataStore.data.first()[Keys.SourceFailover] ?: return LinkedHashMap()
        return runCatching { LinkedHashMap(json.decodeFromString<Map<String, String>>(raw)) }.getOrElse { LinkedHashMap() }
    }

    private suspend fun positionMap(): MutableMap<String, SavedPosition> {
        val raw = context.dataStore.data.first()[Keys.Positions] ?: return mutableMapOf()
        return runCatching { json.decodeFromString<Map<String, SavedPosition>>(raw).toMutableMap() }
            .getOrElse { mutableMapOf() }
    }
}
