package com.albertoc.streamberttv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.albertoc.streamberttv.ui.detail.DetailScreen
import com.albertoc.streamberttv.ui.home.HomeScreen
import com.albertoc.streamberttv.ui.library.LibraryScreen
import com.albertoc.streamberttv.ui.search.SearchScreen
import com.albertoc.streamberttv.ui.settings.SettingsScreen
import com.albertoc.streamberttv.ui.theme.Accent
import com.albertoc.streamberttv.ui.theme.Bg
import com.albertoc.streamberttv.ui.theme.DisplayFont
import com.albertoc.streamberttv.ui.theme.Muted
import com.albertoc.streamberttv.ui.theme.OnBg
import com.albertoc.streamberttv.ui.theme.StreambertTheme
import com.albertoc.streamberttv.ui.theme.SurfaceBright

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            StreambertTheme {
                AppRoot()
            }
        }
    }
}

private data class Dest(val route: String, val label: String, val glyph: String)

/** Fixed rail width — never animate layout size (that reflows the whole content pane on every focus). */
private val RailWidth = 88.dp

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun AppRoot() {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route.orEmpty()
    val onDetail = route.startsWith("detail")
    val destinations = remember {
        listOf(
            Dest("home", "Home", "⌂"),
            Dest("search", "Search", "⌕"),
            Dest("library", "My List", "＋"),
            Dest("settings", "Settings", "⚙"),
        )
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg),
    ) {
        if (!onDetail) {
            Column(
                modifier = Modifier
                    .width(RailWidth)
                    .fillMaxHeight()
                    .background(Color.Black.copy(alpha = 0.88f))
                    .padding(vertical = 24.dp, horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "S",
                    color = Accent,
                    fontFamily = DisplayFont,
                    style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.padding(bottom = 20.dp),
                )
                destinations.forEach { dest ->
                    val selected = route.startsWith(dest.route)
                    RailItem(
                        glyph = dest.glyph,
                        label = dest.label,
                        selected = selected,
                        onClick = {
                            nav.navigate(dest.route) {
                                launchSingleTop = true
                                popUpTo("home")
                            }
                        },
                    )
                }
                Spacer(Modifier.weight(1f))
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            NavHost(
                navController = nav,
                startDestination = "home",
                modifier = Modifier.fillMaxSize(),
            ) {
                composable("home") {
                    HomeScreen(onOpen = { type, id -> nav.navigate("detail/$type/$id") })
                }
                composable("search") {
                    SearchScreen(onOpen = { type, id -> nav.navigate("detail/$type/$id") })
                }
                composable("library") {
                    LibraryScreen(onOpen = { type, id -> nav.navigate("detail/$type/$id") })
                }
                composable("settings") {
                    SettingsScreen()
                }
                composable(
                    route = "detail/{type}/{id}",
                    arguments = listOf(
                        navArgument("type") { type = NavType.StringType },
                        navArgument("id") { type = NavType.IntType },
                    ),
                ) { entry ->
                    DetailScreen(
                        mediaType = entry.arguments?.getString("type") ?: "movie",
                        id = entry.arguments?.getInt("id") ?: 0,
                        onOpenRelated = { type, relatedId -> nav.navigate("detail/$type/$relatedId") },
                        onBack = { nav.popBackStack() },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RailItem(
    glyph: String,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        // Tiny focus scale — large scales feel laggy on low-end sticks.
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f, pressedScale = 1.0f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Accent.copy(alpha = 0.22f) else Color.Transparent,
            contentColor = if (selected) OnBg else Muted,
            focusedContainerColor = SurfaceBright,
            focusedContentColor = OnBg,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(glyph, style = MaterialTheme.typography.titleLarge)
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}
