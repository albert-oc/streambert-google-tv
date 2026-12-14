package com.albertoc.streamberttv.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.albertoc.streamberttv.StreambertApp
import com.albertoc.streamberttv.data.model.CatalogRow
import com.albertoc.streamberttv.data.model.MediaItem
import com.albertoc.streamberttv.ui.components.HeroBillboard
import com.albertoc.streamberttv.ui.components.PosterCard
import com.albertoc.streamberttv.ui.theme.Muted

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun HomeScreen(onOpen: (String, Int) -> Unit) {
    var rows by remember { mutableStateOf<List<CatalogRow>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    // Hero stays fixed after load — updating it on every poster focus tanks low-end TV GPUs.
    var featured by remember { mutableStateOf<MediaItem?>(null) }

    LaunchedEffect(Unit) {
        loading = true
        error = null
        runCatching { StreambertApp.instance.tmdb.homeRows() }
            .onSuccess { loaded ->
                rows = loaded
                featured = loaded
                    .asSequence()
                    .flatMap { it.items.asSequence() }
                    .firstOrNull { !it.backdropPath.isNullOrBlank() }
                    ?: loaded.firstOrNull()?.items?.firstOrNull()
            }
            .onFailure { error = it.message ?: "Failed to load home" }
        loading = false
    }

    val featuredType = remember(featured, rows) {
        featured?.let { it.resolvedType(guessType(rows, it)) } ?: "movie"
    }

    when {
        loading -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Loading your titles…", style = MaterialTheme.typography.titleLarge, color = Muted)
            }
        }
        error != null -> {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(error!!, style = MaterialTheme.typography.bodyLarge, color = Muted)
            }
        }
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 48.dp),
        ) {
            item(key = "hero") {
                HeroBillboard(
                    item = featured,
                    onPlay = {
                        featured?.let { onOpen(featuredType, it.id) }
                    },
                    onMoreInfo = {
                        featured?.let { onOpen(featuredType, it.id) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            items(rows, key = { it.id }) { row ->
                CatalogLane(
                    row = row,
                    onOpen = onOpen,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CatalogLane(
    row: CatalogRow,
    onOpen: (String, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fallbackType = if (row.id.contains("tv")) "tv" else "movie"
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = row.title,
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        ) {
            items(row.items, key = { "${row.id}-${it.id}" }, contentType = { "poster" }) { item ->
                val type = item.resolvedType(fallbackType)
                PosterCard(
                    title = item.displayTitle,
                    posterPath = item.posterPath,
                    onClick = { onOpen(type, item.id) },
                )
            }
        }
    }
}

private fun guessType(rows: List<CatalogRow>, item: MediaItem): String {
    rows.forEach { row ->
        if (row.items.any { it.id == item.id }) {
            return if (row.id.contains("tv")) "tv" else "movie"
        }
    }
    return "movie"
}
