package com.albertoc.streamberttv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.albertoc.streamberttv.data.tmdb.TmdbRepository
import com.albertoc.streamberttv.ui.theme.FocusRing
import com.albertoc.streamberttv.ui.theme.Muted
import com.albertoc.streamberttv.ui.theme.Surface as Surf

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PosterCard(
    title: String,
    posterPath: String?,
    subtitle: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 136.dp,
    showTitle: Boolean = false,
    onFocused: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(4.dp)
    val context = LocalContext.current
    Column(modifier = modifier.width(width)) {
        Surface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(width * 1.5f)
                .then(
                    if (onFocused != null) {
                        Modifier.onFocusChanged { state ->
                            if (state.isFocused) onFocused()
                        }
                    } else {
                        Modifier
                    },
                ),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f, pressedScale = 1.02f),
            shape = ClickableSurfaceDefaults.shape(shape = shape),
            border = ClickableSurfaceDefaults.border(
                border = Border(border = BorderStroke(0.dp, Color.Transparent), shape = shape),
                focusedBorder = Border(border = BorderStroke(2.dp, FocusRing), shape = shape),
                pressedBorder = Border(border = BorderStroke(2.dp, FocusRing), shape = shape),
            ),
            // No glow — soft shadows are expensive on Google TV sticks.
            glow = ClickableSurfaceDefaults.glow(),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = Surf,
                focusedContainerColor = Surf,
                pressedContainerColor = Surf,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(Surf),
                contentAlignment = Alignment.Center,
            ) {
                val url = TmdbRepository.poster(posterPath, "w342")
                if (url != null) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(url)
                            .crossfade(false)
                            .size(342, 513)
                            .build(),
                        contentDescription = title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = title.take(1).uppercase(),
                        style = MaterialTheme.typography.headlineLarge,
                        color = Muted,
                    )
                }
            }
        }
        if (showTitle) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }
        }
    }
}
