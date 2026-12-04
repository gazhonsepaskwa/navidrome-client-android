package dev.eggplayer.navidrome.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.eggplayer.navidrome.data.ThemeMode

private val Night = darkColorScheme(
    primary = Color(0xFFFFB980), onPrimary = Color(0xFF351B0C),
    primaryContainer = Color(0xFF4E2F25), onPrimaryContainer = Color(0xFFFFDBBF),
    secondary = Color(0xFFE9BED4), onSecondary = Color(0xFF422739),
    background = Color(0xFF14121C), onBackground = Color(0xFFF9F3F6),
    surface = Color(0xFF14121C), onSurface = Color(0xFFF9F3F6),
    surfaceVariant = Color(0xFF332B3E), onSurfaceVariant = Color(0xFFC4B8CD),
    surfaceContainer = Color(0xFF211C2B), surfaceContainerHigh = Color(0xFF2B2335),
    outline = Color(0xFF8F8199), outlineVariant = Color(0xFF3D3248),
)
private val Day = lightColorScheme(
    primary = Color(0xFF984519), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDBC3), onPrimaryContainer = Color(0xFF351300),
    secondary = Color(0xFF814A66), onSecondary = Color.White,
    background = Color(0xFFFFF8F4), onBackground = Color(0xFF261C26),
    surface = Color(0xFFFFF8F4), onSurface = Color(0xFF261C26),
    surfaceVariant = Color(0xFFF0E2E9), onSurfaceVariant = Color(0xFF614F60),
    surfaceContainer = Color(0xFFF4E9EE), surfaceContainerHigh = Color(0xFFEDDFE7),
    outline = Color(0xFF877182), outlineVariant = Color(0xFFD9C8D2),
)
private val Ink = lightColorScheme(
    primary = Color.Black, onPrimary = Color.White, primaryContainer = Color.Black, onPrimaryContainer = Color.White,
    secondary = Color.Black, onSecondary = Color.White, secondaryContainer = Color.White, onSecondaryContainer = Color.Black,
    tertiary = Color.Black, onTertiary = Color.White, tertiaryContainer = Color.White, onTertiaryContainer = Color.Black,
    background = Color.White, onBackground = Color.Black,
    surface = Color.White, onSurface = Color.Black, surfaceVariant = Color.White, onSurfaceVariant = Color.Black,
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White,
    outline = Color.Black, outlineVariant = Color.Black, error = Color.Black, onError = Color.White,
)
private val Type = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black,
        fontSize = 54.sp, lineHeight = 55.sp, letterSpacing = (-2.5).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.Black, fontSize = 34.sp, lineHeight = 37.sp, letterSpacing = (-1.1).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.ExtraBold, fontSize = 27.sp, lineHeight = 32.sp, letterSpacing = (-0.6).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 26.sp, letterSpacing = (-0.35).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 19.sp),
)

val LocalInk = staticCompositionLocalOf { false }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EggPlayerTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when (mode) {
        ThemeMode.Night -> Night
        ThemeMode.Day -> Day
        ThemeMode.Ink -> Ink
        ThemeMode.Dynamic -> if (Build.VERSION.SDK_INT >= 31) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (dark) Night else Day
    }
    CompositionLocalProvider(LocalInk provides (mode == ThemeMode.Ink)) {
        MaterialTheme(colorScheme = colors, typography = Type) {
            val ripple = LocalRippleConfiguration.current
            CompositionLocalProvider(
                LocalRippleConfiguration provides if (mode == ThemeMode.Ink) null else ripple,
                content = content,
            )
        }
    }
}
