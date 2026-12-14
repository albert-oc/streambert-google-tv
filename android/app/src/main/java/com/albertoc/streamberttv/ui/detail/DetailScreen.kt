package com.albertoc.streamberttv.ui.detail

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import com.albertoc.streamberttv.StreambertApp
import com.albertoc.streamberttv.data.model.Episode
import com.albertoc.streamberttv.data.model.HistoryEntry
import com.albertoc.streamberttv.data.model.LibraryEntry
import com.albertoc.streamberttv.data.model.MediaItem
import com.albertoc.streamberttv.data.model.MovieDetails
import com.albertoc.streamberttv.data.model.TvDetails
import com.albertoc.streamberttv.data.source.PlayerSources
import com.albertoc.streamberttv.data.source.SubtitleLanguages
import com.albertoc.streamberttv.data.tmdb.AniListClient
import com.albertoc.streamberttv.data.tmdb.TmdbRepository
import com.albertoc.streamberttv.ui.components.DropdownOption
import com.albertoc.streamberttv.ui.components.PosterCard
import com.albertoc.streamberttv.ui.components.TvDropdown
import com.albertoc.streamberttv.ui.player.PlayerActivity
import com.albertoc.streamberttv.ui.player.PlayerActivity.Companion.MODE_AUTO
import com.albertoc.streamberttv.ui.player.PlayerActivity.Companion.MODE_EXO
import com.albertoc.streamberttv.ui.player.PlayerActivity.Companion.MODE_WEB
import com.albertoc.streamberttv.ui.theme.Accent
import com.albertoc.streamberttv.ui.theme.AccentSoft
import com.albertoc.streamberttv.ui.theme.HeroScrim
import com.albertoc.streamberttv.ui.theme.HeroSideScrim
import com.albertoc.streamberttv.ui.theme.Muted
import com.albertoc.streamberttv.ui.theme.OnBg
import com.albertoc.streamberttv.ui.theme.Surface as AppSurface
import com.albertoc.streamberttv.ui.theme.SurfaceBright
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun DetailScreen(
    mediaType: String,
    id: Int,
    onOpenRelated: (String, Int) -> Unit,
    onBack: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = StreambertApp.instance.settings
    val tmdb = StreambertApp.instance.tmdb

    var movie by remember { mutableStateOf<MovieDetails?>(null) }
    var tv by remember { mutableStateOf<TvDetails?>(null) }
    var episodes by remember { mutableStateOf<List<Episode>>(emptyList()) }
    var related by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var season by remember { mutableIntStateOf(1) }
    var inLibrary by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var sourceId by remember { mutableStateOf("viddrift") }
    var quality by remember { mutableStateOf("auto") }
    var subLang by remember { mutableStateOf("en") }
    var playerMode by remember { mutableStateOf(MODE_WEB) }

    LaunchedEffect(mediaType, id) {
        loading = true
        error = null
        sourceId = settings.getPlayerSource()
        quality = settings.getPreferredQuality()
        subLang = settings.getSubtitleLang()
        playerMode = settings.getPlayerMode()
        inLibrary = settings.isInLibrary(id, mediaType)
        runCatching {
            if (mediaType == "tv") {
                val details = tmdb.tv(id)
                tv = details
                movie = null
                val firstSeason = details.seasons.firstOrNull { it.seasonNumber > 0 }?.seasonNumber ?: 1
                season = firstSeason
                episodes = tmdb.season(id, firstSeason).episodes
            } else {
                movie = tmdb.movie(id)
                tv = null
                episodes = emptyList()
            }
            related = tmdb.recommendations(mediaType, id)
        }.onFailure { error = it.message }
        loading = false
    }

    LaunchedEffect(season, mediaType, id) {
        if (mediaType != "tv") return@LaunchedEffect
        runCatching { episodes = tmdb.season(id, season).episodes }
    }

    val title = movie?.displayTitle ?: tv?.displayTitle ?: "…"
    val overview = movie?.overview ?: tv?.overview
    val poster = movie?.posterPath ?: tv?.posterPath
    val backdrop = movie?.backdropPath ?: tv?.backdropPath
    val vote = movie?.voteAverage ?: tv?.voteAverage
    val year = movie?.year ?: tv?.year
    val isAnime = movie?.isAnime == true || tv?.isAnime == true

    val sourceOptions = remember(isAnime) {
        PlayerSources.all
            .filter { isAnime || !it.nativeHls }
            .map { src ->
                DropdownOption(
                    value = src.id,
                    label = buildString {
                        append(src.label)
                        src.note?.let { append(" · $it") }
                    },
                )
            }
    }
    val qualityOptions = remember {
        listOf(
            DropdownOption("auto", "Auto"),
            DropdownOption("1080", "1080p"),
            DropdownOption("720", "720p"),
            DropdownOption("480", "480p"),
        )
    }
    val languageOptions = remember {
        SubtitleLanguages.defaults.map { DropdownOption(it.code, it.label) }
    }
    val engineOptions = remember {
        listOf(
            DropdownOption(MODE_WEB, "Web (like desktop)"),
            DropdownOption(MODE_AUTO, "Auto (web-first)"),
            DropdownOption(MODE_EXO, "Native (experimental)"),
        )
    }

    fun play(episode: Episode? = null) {
        scope.launch {
            settings.setPlayerSource(sourceId)
            settings.setPreferredQuality(quality)
            settings.setSubtitleLang(subLang)
            settings.setPlayerMode(playerMode)
            val audio = settings.getAnimeAudio()
            val debug = settings.getPlayerDebug()
            var playSource = sourceId
            var anilistId: Int? = null
            var preferAnime = false
            if (isAnime) {
                anilistId = runCatching { AniListClient().findId(title) }.getOrNull()
                preferAnime = anilistId != null && PlayerSources.byId(playSource).supportsAnime &&
                    !PlayerSources.byId(playSource).nativeHls
                if (playSource == "hianime") {
                    preferAnime = false
                } else if (!preferAnime && PlayerSources.byId("vidnest").supportsAnime && anilistId != null &&
                    playSource != "hianime"
                ) {
                    if (PlayerSources.byId(playSource).animeUrl == null && !PlayerSources.byId(playSource).nativeHls) {
                        playSource = "vidnest"
                        preferAnime = true
                    }
                }
            }
            val url = if (PlayerSources.byId(playSource).nativeHls) {
                ""
            } else {
                PlayerSources.buildUrl(
                    sourceId = playSource,
                    mediaType = mediaType,
                    tmdbId = id,
                    season = episode?.seasonNumber ?: if (mediaType == "tv") season else null,
                    episode = episode?.episodeNumber,
                    subtitleLang = subLang.takeIf { it != "off" },
                    anilistId = anilistId,
                    animeAudio = audio,
                    preferAnimeRoute = preferAnime,
                )
            }
            settings.addHistory(
                HistoryEntry(
                    id = id,
                    mediaType = mediaType,
                    title = title,
                    posterPath = poster,
                    watchedAt = System.currentTimeMillis(),
                    season = episode?.seasonNumber ?: if (mediaType == "tv") season else null,
                    episode = episode?.episodeNumber,
                    episodeName = episode?.name,
                ),
            )
            context.startActivity(
                Intent(context, PlayerActivity::class.java).apply {
                    putExtra(PlayerActivity.EXTRA_URL, url)
                    putExtra(PlayerActivity.EXTRA_TITLE, title)
                    putExtra(PlayerActivity.EXTRA_SOURCE, playSource)
                    putExtra(PlayerActivity.EXTRA_QUALITY, quality)
                    putExtra(PlayerActivity.EXTRA_IS_ANIME, isAnime)
                    putExtra(
                        PlayerActivity.EXTRA_EPISODE,
                        episode?.episodeNumber ?: 1,
                    )
                    putExtra(PlayerActivity.EXTRA_ANIME_AUDIO, audio)
                    putExtra(PlayerActivity.EXTRA_SUBTITLE_LANG, subLang)
                    putExtra(PlayerActivity.EXTRA_PLAYER_MODE, playerMode)
                    putExtra(PlayerActivity.EXTRA_PLAYER_DEBUG, debug)
                },
            )
        }
    }

    when {
        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Loading…", color = Muted, style = MaterialTheme.typography.titleLarge)
        }
        error != null -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(error!!, color = Muted)
        }
        else -> Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .background(Color.Black),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(460.dp),
            ) {
                AsyncImage(
                    model = TmdbRepository.backdrop(backdrop, "w1280")
                        ?: TmdbRepository.poster(poster, "w780"),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(Modifier.fillMaxSize().background(HeroScrim))
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(HeroSideScrim),
                )
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(140.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black))),
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 40.dp, end = 40.dp, bottom = 28.dp)
                        .widthIn(max = 720.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("STREAMBERT", color = Accent, style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = title,
                        style = MaterialTheme.typography.displayMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        buildString {
                            year?.let { append(it) }
                            vote?.let {
                                if (isNotEmpty()) append("  ·  ")
                                append("%.1f".format(it))
                            }
                            if (isAnime) {
                                if (isNotEmpty()) append("  ·  ")
                                append("Anime")
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Muted,
                    )
                    Text(
                        overview.orEmpty().ifBlank { "No overview." },
                        style = MaterialTheme.typography.bodyLarge,
                        color = Muted,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DetailChip(
                            label = "◀ Back",
                            primary = false,
                            onClick = onBack,
                        )
                        DetailChip(
                            label = if (mediaType == "tv") "▶  Play episode" else "▶  Play",
                            primary = true,
                            onClick = { play(if (mediaType == "tv") episodes.firstOrNull() else null) },
                        )
                        DetailChip(
                            label = if (inLibrary) "✓ My List" else "+ My List",
                            primary = false,
                            onClick = {
                                scope.launch {
                                    val saved = settings.toggleLibrary(
                                        LibraryEntry(
                                            id = id,
                                            mediaType = mediaType,
                                            title = title,
                                            posterPath = poster,
                                            voteAverage = vote,
                                            year = year,
                                            savedAt = System.currentTimeMillis(),
                                        ),
                                    )
                                    inLibrary = saved
                                }
                            },
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 40.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                // Engine first — then only the knobs that matter for that engine.
                TvDropdown(
                    label = "Player engine",
                    value = playerMode,
                    options = engineOptions,
                    onSelect = {
                        playerMode = it
                        scope.launch { settings.setPlayerMode(it) }
                    },
                    modifier = Modifier.fillMaxWidth(0.45f),
                )

                val webLike = playerMode == MODE_WEB || playerMode == MODE_AUTO
                val nativeLike = playerMode == MODE_EXO || playerMode == MODE_AUTO
                Text(
                    text = when (playerMode) {
                        MODE_EXO -> "Native player settings"
                        MODE_AUTO -> "Auto settings (web first; quality applies if native HLS is used)"
                        else -> "Web player settings"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted,
                )

                Text("Source", style = MaterialTheme.typography.labelMedium, color = Muted)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(sourceOptions, key = { it.value }) { option ->
                        val selected = sourceId == option.value
                        DetailChip(
                            label = if (selected) "✓ ${option.label}" else option.label,
                            primary = selected,
                            onClick = {
                                sourceId = option.value
                                scope.launch { settings.setPlayerSource(option.value) }
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (webLike) {
                        TvDropdown(
                            label = "Subtitle language",
                            value = subLang,
                            options = languageOptions,
                            onSelect = {
                                subLang = it
                                scope.launch { settings.setSubtitleLang(it) }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (nativeLike) {
                        TvDropdown(
                            label = "Quality",
                            value = quality,
                            options = qualityOptions,
                            onSelect = {
                                quality = it
                                scope.launch { settings.setPreferredQuality(it) }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (playerMode == MODE_EXO) {
                            TvDropdown(
                                label = "Preferred subtitle",
                                value = subLang,
                                options = languageOptions,
                                onSelect = {
                                    subLang = it
                                    scope.launch { settings.setSubtitleLang(it) }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                if (mediaType == "tv") {
                    val seasons = tv?.seasons?.filter { it.seasonNumber > 0 }.orEmpty()
                    Text("Episodes", style = MaterialTheme.typography.headlineMedium)
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 4.dp),
                    ) {
                        items(seasons, key = { it.seasonNumber }) { s ->
                            DetailChip(
                                label = if (s.seasonNumber == season) "S${s.seasonNumber} ✓" else "S${s.seasonNumber}",
                                primary = s.seasonNumber == season,
                                onClick = { season = s.seasonNumber },
                            )
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(episodes, key = { it.id }) { ep ->
                            EpisodeCard(episode = ep, onClick = { play(ep) })
                        }
                    }
                }

                if (related.isNotEmpty()) {
                    Text("More like this", style = MaterialTheme.typography.headlineMedium)
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 2.dp),
                    ) {
                        items(related, key = { it.id }) { item ->
                            PosterCard(
                                title = item.displayTitle,
                                posterPath = item.posterPath,
                                onClick = { onOpenRelated(mediaType, item.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DetailChip(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(4.dp)
    // Light chips need dark ink; never rely on typography-baked colors.
    val idleBg = if (primary) OnBg else SurfaceBright.copy(alpha = 0.85f)
    val idleFg = if (primary) Color.Black else OnBg
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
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
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodeCard(episode: Episode, onClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Surface(
        onClick = onClick,
        modifier = Modifier.width(280.dp),
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = AppSurface,
            focusedContainerColor = SurfaceBright,
            contentColor = OnBg,
            focusedContentColor = OnBg,
        ),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .background(SurfaceBright),
                contentAlignment = Alignment.Center,
            ) {
                val still = TmdbRepository.backdrop(episode.stillPath, "w500")
                if (still != null) {
                    AsyncImage(
                        model = still,
                        contentDescription = episode.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text("E${episode.episodeNumber}", color = Muted)
                }
            }
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "E${episode.episodeNumber}  ${episode.name.orEmpty()}".trim(),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    episode.overview.orEmpty().ifBlank { " " },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = Muted,
                )
            }
        }
    }
}
