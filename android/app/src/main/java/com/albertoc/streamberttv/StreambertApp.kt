package com.albertoc.streamberttv

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import com.albertoc.streamberttv.data.local.AppSettings
import com.albertoc.streamberttv.data.source.PlayerSources
import com.albertoc.streamberttv.data.tmdb.TmdbRepository
import kotlinx.coroutines.runBlocking
import java.io.File

class StreambertApp : Application(), ImageLoaderFactory {
    lateinit var settings: AppSettings
        private set
    lateinit var tmdb: TmdbRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = AppSettings(this)
        // Import before any screen can race TMDB calls.
        runBlocking { importTokenFileIfNeeded() }
        tmdb = TmdbRepository(settings)
        PlayerSources // warm object
    }

    /** Lean Coil defaults for weak Google TV sticks. */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .crossfade(false)
            .allowRgb565(true)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.18)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(64L * 1024L * 1024L)
                    .build()
            }
            .build()

    private suspend fun importTokenFileIfNeeded() {
        if (settings.getApiKey().isNotBlank()) return
        val candidates = listOfNotNull(
            File(filesDir, "streambert_tmdb_token.txt"),
            getExternalFilesDir(null)?.let { File(it, "streambert_tmdb_token.txt") },
            File("/sdcard/Android/data/$packageName/files/streambert_tmdb_token.txt"),
            File("/sdcard/streambert_tmdb_token.txt"),
        )
        val source = candidates.firstOrNull { it.exists() && it.canRead() } ?: return
        val token = runCatching { source.readText().trim() }.getOrNull().orEmpty()
        if (token.isNotBlank()) {
            settings.setApiKey(token)
            candidates.forEach { runCatching { it.delete() } }
        }
    }

    companion object {
        lateinit var instance: StreambertApp
            private set
    }
}
