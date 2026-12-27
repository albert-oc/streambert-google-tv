package com.albertoc.streamberttv.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.albertoc.streamberttv.StreambertApp
import com.albertoc.streamberttv.data.model.HistoryEntry
import com.albertoc.streamberttv.ui.components.PosterCard
import com.albertoc.streamberttv.ui.theme.Muted
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun LibraryScreen(onOpen: (String, Int) -> Unit) {
    val settings = StreambertApp.instance.settings
    val library by settings.library.collectAsState(initial = emptyList())
    val history by settings.history.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val historyFocus = remember { mutableMapOf<String, FocusRequester>() }
    var refocusIndex by remember { mutableStateOf<Int?>(null) }

    // Removing the focused poster drops focus back to the rail; move it to the poster that took its place.
    LaunchedEffect(history) {
        val index = refocusIndex ?: return@LaunchedEffect
        refocusIndex = null
        val target = history.getOrNull(index.coerceAtMost(history.lastIndex)) ?: return@LaunchedEffect
        withFrameNanos { }
        runCatching { historyFocus[historyKey(target)]?.requestFocus() }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 24.dp),
        contentPadding = PaddingValues(bottom = 64.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        item {
            Text(
                "My List",
                style = MaterialTheme.typography.displayMedium,
                modifier = Modifier.padding(horizontal = 28.dp),
            )
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.padding(horizontal = 28.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        "Continue Watching",
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    if (history.isNotEmpty()) {
                        Text(
                            "Hold OK on a title to remove it",
                            color = Muted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (history.isEmpty()) {
                    Text(
                        "Nothing watched yet",
                        color = Muted,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 28.dp),
                    )
                } else {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 8.dp),
                    ) {
                        itemsIndexed(history, key = { _, item -> historyKey(item) }) { index, item ->
                            val subtitle = buildString {
                                item.season?.let { append("S$it") }
                                item.episode?.let { append("E$it") }
                            }.ifBlank { null }
                            PosterCard(
                                title = item.title,
                                posterPath = item.posterPath,
                                subtitle = subtitle,
                                showTitle = true,
                                onClick = { onOpen(item.mediaType, item.id) },
                                onLongClick = {
                                    refocusIndex = index
                                    scope.launch { settings.removeHistory(item) }
                                },
                                modifier = Modifier.focusRequester(
                                    historyFocus.getOrPut(historyKey(item)) { FocusRequester() },
                                ),
                            )
                        }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    "Saved",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(horizontal = 28.dp),
                )
                if (library.isEmpty()) {
                    Text(
                        "Save titles from a detail screen",
                        color = Muted,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 28.dp),
                    )
                } else {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 8.dp),
                    ) {
                        items(library, key = { "${it.mediaType}-${it.id}" }) { item ->
                            PosterCard(
                                title = item.title,
                                posterPath = item.posterPath,
                                subtitle = item.year,
                                showTitle = true,
                                onClick = { onOpen(item.mediaType, item.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun historyKey(item: HistoryEntry) =
    "${item.mediaType}-${item.id}-${item.season}-${item.episode}-${item.watchedAt}"
