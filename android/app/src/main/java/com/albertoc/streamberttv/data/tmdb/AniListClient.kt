package com.albertoc.streamberttv.data.tmdb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class AniListClient {
    private val client = OkHttpClient()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun findId(title: String): Int? = withContext(Dispatchers.IO) {
        val query =
            "query(\$search:String){Media(search:\$search,type:ANIME,sort:SEARCH_MATCH){id}}"
        val payload = buildJsonObject {
            put("query", query)
            put("variables", buildJsonObject { put("search", title) })
        }.toString()
        val req = Request.Builder()
            .url("https://graphql.anilist.co")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Accept", "application/json")
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@withContext null
            val root = json.parseToJsonElement(res.body?.string().orEmpty()).jsonObject
            val media = (root["data"] as? JsonObject)?.get("Media")?.jsonObject ?: return@withContext null
            media["id"]?.jsonPrimitive?.intOrNull
        }
    }
}
