package com.albertoc.streamberttv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.albertoc.streamberttv.data.model.MediaItem
import com.albertoc.streamberttv.data.tmdb.TmdbRepository
import com.albertoc.streamberttv.ui.theme.Accent
import com.albertoc.streamberttv.ui.theme.AccentSoft
import com.albertoc.streamberttv.ui.theme.BgElevated
import com.albertoc.streamberttv.ui.theme.HeroScrim
import com.albertoc.streamberttv.ui.theme.HeroSideScrim
import com.albertoc.streamberttv.ui.theme.Muted
import com.albertoc.streamberttv.ui.theme.OnBg
import com.albertoc.streamberttv.ui.theme.SurfaceBright

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun HeroBillboard(
    item: MediaItem?,
    onPlay: () -> Unit,
    onMoreInfo: () -> Unit,
    modifier: Modifier = Modifier,
    brandLabel: String = "STREAMBERT ORIGINAL",
) {
    val context = LocalContext.current
    val path = item?.backdropPath ?: item?.posterPath
    val imageUrl = remember(path) {
        TmdbRepository.backdrop(path, "w780") ?: TmdbRepository.poster(path, "w500")
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(380.dp)
            .background(BgElevated),
    ) {
        if (imageUrl != null) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(imageUrl)
                    .crossfade(false)
                    .size(780, 440)
                    .build(),
                contentDescription = item?.displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .align(Alignment.CenterEnd),
            )
        }
        Box(Modifier.fillMaxSize().background(HeroScrim))
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.72f)
                .background(HeroSideScrim),
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(100.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black))),
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.55f)
                .padding(start = 8.dp, end = 24.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = brandLabel,
                style = MaterialTheme.typography.labelMedium,
                color = Accent,
            )
            Text(
                text = item?.displayTitle ?: "…",
                style = MaterialTheme.typography.displayMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = OnBg,
            )
            val meta = remember(item?.id) {
                buildString {
                    item?.year?.let { append(it) }
                    item?.voteAverage?.takeIf { it > 0 }?.let {
                        if (isNotEmpty()) append("  ·  ")
                        append("%.1f".format(it))
                    }
                    item?.resolvedType()?.uppercase()?.let {
                        if (isNotEmpty()) append("  ·  ")
                        append(it)
                    }
                }
            }
            if (meta.isNotBlank()) {
                Text(meta, style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            Text(
                text = item?.overview.orEmpty().ifBlank { " " },
                style = MaterialTheme.typography.bodyLarge,
                color = Muted,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 560.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(top = 6.dp),
            ) {
                HeroAction(
                    label = "▶  Play",
                    primary = true,
                    onClick = onPlay,
                )
                HeroAction(
                    label = "More info",
                    primary = false,
                    onClick = onMoreInfo,
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun HeroAction(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(4.dp)
    val idleBg = if (primary) OnBg else SurfaceBright.copy(alpha = 0.75f)
    val idleFg = if (primary) Color.Black else OnBg
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f, pressedScale = 1.0f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = idleBg,
            contentColor = idleFg,
            focusedContainerColor = Accent,
            focusedContentColor = Color.White,
            pressedContainerColor = AccentSoft,
            pressedContentColor = Color.White,
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
        )
    }
}
