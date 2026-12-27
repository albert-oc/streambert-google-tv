package com.albertoc.streamberttv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import com.albertoc.streamberttv.R

/** Streambert red — Netflix-adjacent cinematic palette, brand kept front and center. */
val Accent = Color(0xFFE50914)
val AccentSoft = Color(0xFFB20710)
val Bg = Color(0xFF000000)
val BgElevated = Color(0xFF141414)
val Surface = Color(0xFF1A1A1A)
val SurfaceBright = Color(0xFF2A2A2A)
val OnBg = Color(0xFFF5F5F5)
val Muted = Color(0xFFB3B3B3)
val FocusRing = Color(0xFFFFFFFF)

val Outfit = FontFamily(
    Font(R.font.outfit_regular, FontWeight.Normal),
    Font(R.font.outfit_semibold, FontWeight.SemiBold),
    Font(R.font.outfit_bold, FontWeight.Bold),
)

val DisplayFont = FontFamily(
    Font(R.font.bebas_neue, FontWeight.Normal),
)

val HeroScrim = Brush.verticalGradient(
    colorStops = arrayOf(
        0.0f to Color.Black.copy(alpha = 0.15f),
        0.45f to Color.Black.copy(alpha = 0.45f),
        0.78f to Color.Black.copy(alpha = 0.92f),
        1.0f to Color.Black,
    ),
)

val HeroSideScrim = Brush.horizontalGradient(
    colorStops = arrayOf(
        0.0f to Color.Black.copy(alpha = 0.88f),
        0.42f to Color.Black.copy(alpha = 0.55f),
        0.72f to Color.Black.copy(alpha = 0.15f),
        1.0f to Color.Transparent,
    ),
)

val BottomFade = Brush.verticalGradient(
    colors = listOf(Color.Transparent, Color.Black),
)

// Do not bake colors into typography — chips/buttons rely on LocalContentColor
// for contrast on light vs dark surfaces.
private val StreambertTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.Normal,
        fontSize = 64.sp,
        letterSpacing = 1.2.sp,
    ),
    displayMedium = TextStyle(
        fontFamily = DisplayFont,
        fontWeight = FontWeight.Normal,
        fontSize = 48.sp,
        letterSpacing = 1.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = Outfit,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Outfit,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = Outfit,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = Outfit,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = Outfit,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = Outfit,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = Outfit,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = Outfit,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        letterSpacing = 0.6.sp,
    ),
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun StreambertTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = Color.White,
            secondary = AccentSoft,
            background = Bg,
            onBackground = OnBg,
            surface = Surface,
            onSurface = OnBg,
            border = SurfaceBright,
        ),
        typography = StreambertTypography,
    ) {
        // tv-material defaults LocalContentColor to black; only Surface overrides it, and screens draw on raw Bg.
        CompositionLocalProvider(LocalContentColor provides OnBg, content = content)
    }
}
