package com.albertoc.streamberttv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.albertoc.streamberttv.StreambertApp
import com.albertoc.streamberttv.data.source.PlayerSources
import com.albertoc.streamberttv.data.source.SubtitleLanguages
import com.albertoc.streamberttv.ui.theme.Accent
import com.albertoc.streamberttv.ui.theme.AccentSoft
import com.albertoc.streamberttv.ui.theme.Muted
import com.albertoc.streamberttv.ui.theme.OnBg
import com.albertoc.streamberttv.ui.theme.Surface as AppSurface
import com.albertoc.streamberttv.ui.theme.SurfaceBright
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen() {
    val settings = StreambertApp.instance.settings
    val scope = rememberCoroutineScope()
    val apiKey by settings.apiKey.collectAsState(initial = "")
    val lang by settings.tmdbLang.collectAsState(initial = "en-US")
    val source by settings.playerSource.collectAsState(initial = "viddrift")
    val subLang by settings.subtitleLang.collectAsState(initial = "en")
    val animeAudio by settings.animeAudio.collectAsState(initial = "sub")
    val playerDebug by settings.playerDebug.collectAsState(initial = false)
    var draftKey by remember(apiKey) { mutableStateOf(apiKey) }
    var message by remember { mutableStateOf<String?>(null) }
    var phoneUrl by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    DisposableEffect(Unit) {
        val server = TokenServer { token ->
            scope.launch {
                settings.setApiKey(token)
                message = "Token received from your phone and saved"
            }
        }
        phoneUrl = server.start(context)
        onDispose { server.stop() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.displayMedium)
        Text("TMDB Read Access Token", style = MaterialTheme.typography.labelMedium, color = Muted)
        TokenHelp(phoneUrl)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            colors = SurfaceDefaults.colors(containerColor = AppSurface),
            shape = RoundedCornerShape(6.dp),
        ) {
            BasicTextField(
                value = draftKey,
                onValueChange = { draftKey = it },
                singleLine = true,
                cursorBrush = SolidColor(OnBg),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = OnBg),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                decorationBox = { inner ->
                    if (draftKey.isEmpty()) {
                        Text("Paste JWT token…", color = Muted, style = MaterialTheme.typography.bodyLarge)
                    }
                    inner()
                },
            )
        }
        SettingChip("Save token") {
            scope.launch {
                settings.setApiKey(draftKey)
                message = "API token saved"
            }
        }
        message?.let { Text(it, color = Accent, style = MaterialTheme.typography.bodyMedium) }

        SettingGroup("Metadata language") {
            listOf("en-US", "es-ES", "es-MX").forEach { value ->
                SettingChip(if (lang == value) "$value ✓" else value, selected = lang == value) {
                    scope.launch { settings.setTmdbLang(value) }
                }
            }
        }

        SettingGroup("Default player source") {
            PlayerSources.all.forEach { src ->
                val mark = if (source == src.id) " ✓" else ""
                SettingChip(
                    src.label + (src.note?.let { " ($it)" } ?: "") + mark,
                    selected = source == src.id,
                ) {
                    scope.launch { settings.setPlayerSource(src.id) }
                }
            }
        }

        SettingGroup("Default subtitle language") {
            SubtitleLanguages.defaults.forEach { item ->
                SettingChip(
                    if (subLang == item.code) "${item.label} ✓" else item.label,
                    selected = subLang == item.code,
                ) {
                    scope.launch { settings.setSubtitleLang(item.code) }
                }
            }
        }

        SettingGroup("Anime audio") {
            listOf("sub", "dub").forEach { value ->
                SettingChip(if (animeAudio == value) "$value ✓" else value, selected = animeAudio == value) {
                    scope.launch { settings.setAnimeAudio(value) }
                }
            }
        }

        SettingGroup("Player debug logging") {
            SettingChip(if (playerDebug) "Logging on ✓" else "Logging on", selected = playerDebug) {
                scope.launch { settings.setPlayerDebug(true) }
            }
            SettingChip(if (!playerDebug) "Logging off ✓" else "Logging off", selected = !playerDebug) {
                scope.launch { settings.setPlayerDebug(false) }
            }
        }

        Text(
            "Fork of Streambert (GPL-3.0). Upstream: truelockmc/streambert.",
            color = Muted,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 12.dp, bottom = 32.dp),
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TokenHelp(phoneUrl: String?) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        colors = SurfaceDefaults.colors(containerColor = AppSurface),
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (phoneUrl != null) QrCode(phoneUrl, size = 150.dp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                Text("Skip typing with the remote. Use your phone instead:", style = MaterialTheme.typography.titleMedium)
                if (phoneUrl != null) {
                    Text(
                        "1. Scan the code with your phone's camera (phone on the same Wi-Fi as the TV), " +
                            "paste the token on the page that opens and tap Save to TV. It's saved here right away.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("Or open this address on the phone: $phoneUrl", style = MaterialTheme.typography.bodySmall, color = Muted)
                } else {
                    Text(
                        "1. Phone page unavailable: the TV has no network address right now.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Muted,
                    )
                }
                Text(
                    "2. Or use the Google TV app on your phone: open its remote, select the token field below, " +
                        "then tap the keyboard button in the app to type or paste the token, and press Save token.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingGroup(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = Muted)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SettingChip(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(4.dp)
    val idleBg = if (selected) OnBg else SurfaceBright.copy(alpha = 0.75f)
    val idleFg = if (selected) androidx.compose.ui.graphics.Color.Black else OnBg
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = idleBg,
            contentColor = idleFg,
            focusedContainerColor = Accent,
            focusedContentColor = androidx.compose.ui.graphics.Color.White,
            pressedContainerColor = AccentSoft,
            pressedContentColor = androidx.compose.ui.graphics.Color.White,
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}
