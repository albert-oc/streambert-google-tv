package com.albertoc.streamberttv.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.albertoc.streamberttv.StreambertApp
import com.albertoc.streamberttv.data.model.MediaItem
import com.albertoc.streamberttv.ui.components.PosterCard
import com.albertoc.streamberttv.ui.theme.Muted
import com.albertoc.streamberttv.ui.theme.OnBg
import com.albertoc.streamberttv.ui.theme.Surface as AppSurface
import kotlinx.coroutines.delay

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SearchScreen(onOpen: (String, Int) -> Unit) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query) {
        if (query.length < 2) {
            results = emptyList()
            return@LaunchedEffect
        }
        delay(350)
        error = null
        runCatching { StreambertApp.instance.tmdb.search(query) }
            .onSuccess { results = it }
            .onFailure { error = it.message }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text("Search", style = MaterialTheme.typography.displayMedium)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            colors = androidx.tv.material3.SurfaceDefaults.colors(containerColor = AppSurface),
            shape = RoundedCornerShape(6.dp),
        ) {
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                cursorBrush = SolidColor(OnBg),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = OnBg),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text("Type a title…", style = MaterialTheme.typography.bodyLarge, color = Muted)
                    }
                    inner()
                },
            )
        }
        error?.let { Text(it, color = Muted) }
        if (query.length >= 2 && results.isEmpty() && error == null) {
            Text("No matches", color = Muted, style = MaterialTheme.typography.bodyLarge)
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(148.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(bottom = 48.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(results, key = { "${it.mediaType}-${it.id}" }) { item ->
                PosterCard(
                    title = item.displayTitle,
                    posterPath = item.posterPath,
                    subtitle = item.resolvedType().uppercase() + (item.year?.let { " · $it" } ?: ""),
                    showTitle = true,
                    onClick = { onOpen(item.resolvedType(), item.id) },
                )
            }
        }
    }
}
