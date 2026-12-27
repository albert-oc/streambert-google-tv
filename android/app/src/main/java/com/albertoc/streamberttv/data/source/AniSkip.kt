package com.albertoc.streamberttv.data.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Request

/** AniSkip API v2 (MyAnimeList ids), as in desktop Streambert's src/utils/aniSkip.js. */
object AniSkip {
    data class Interval(val start: Double, val end: Double)

    private val json = Json { ignoreUnknownKeys = true }
    private val cache = HashMap<String, Interval?>()

    suspend fun intro(malId: Int, episode: Int): Interval? = withContext(Dispatchers.IO) {
        val key = "${malId}_$episode"
        synchronized(cache) { if (cache.containsKey(key)) return@withContext cache[key] }
        val url = "https://api.aniskip.com/v2/skip-times/$malId/$episode" +
            "?types[]=op&types[]=ed&types[]=mixed-op&types[]=mixed-ed&episodeLength=0"
        val result = runCatching {
            HiAnime.client.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { res ->
                if (res.code == 404) return@use null
                if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
                val root = json.parseToJsonElement(res.body?.string().orEmpty()).jsonObject
                if ((root["found"] as? JsonPrimitive)?.booleanOrNull != true) return@use null
                (root["results"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstNotNullOfOrNull { entry ->
                    val type = (entry["skipType"] as? JsonPrimitive)?.contentOrNull
                    val interval = entry["interval"] as? JsonObject
                    val start = (interval?.get("startTime") as? JsonPrimitive)?.doubleOrNull
                    val end = (interval?.get("endTime") as? JsonPrimitive)?.doubleOrNull
                    if ((type == "op" || type == "mixed-op") && start != null && end != null && end > start) Interval(start, end) else null
                }
            }
        }
        if (result.isFailure) return@withContext null
        result.getOrNull().also { value -> synchronized(cache) { cache[key] = value } }
    }
}
