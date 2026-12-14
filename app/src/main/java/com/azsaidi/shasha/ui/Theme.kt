package com.azsaidi.shasha.ui

import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.azsaidi.shasha.R

/** Nearly black grays, with light gray where an app usually has its colour. */
private val Dark = darkColorScheme(
    primary = Color(0xFFD5D8DC),
    onPrimary = Color(0xFF131416),
    primaryContainer = Color(0xFF3A3D42),
    onPrimaryContainer = Color(0xFFF1F2F4),
    secondary = Color(0xFFD5D8DC),
    onSecondary = Color(0xFF131416),
    secondaryContainer = Color(0xFF3A3D42),
    onSecondaryContainer = Color(0xFFF1F2F4),
    tertiary = Color(0xFFD5D8DC),
    onTertiary = Color(0xFF131416),
    background = Color(0xFF111214),
    onBackground = Color(0xFFF1F2F4),
    surface = Color(0xFF111214),
    onSurface = Color(0xFFF1F2F4),
    surfaceVariant = Color(0xFF232528),
    onSurfaceVariant = Color(0xFFA6AAB0),
    surfaceTint = Color(0xFFD5D8DC),
    surfaceContainerLowest = Color(0xFF0B0C0D),
    surfaceContainerLow = Color(0xFF16181A),
    surfaceContainer = Color(0xFF1A1C1E),
    surfaceContainerHigh = Color(0xFF212326),
    surfaceContainerHighest = Color(0xFF2B2E32),
    outline = Color(0xFF71767D),
    outlineVariant = Color(0xFF323539),
    error = Color(0xFFF87171),
)

/** Has no Arabic letters: those come from the system's font by themselves. */
private val Overpass = FontFamily(
    Font(R.font.overpass_regular, FontWeight.Normal),
    Font(R.font.overpass_medium, FontWeight.Medium),
    Font(R.font.overpass_semibold, FontWeight.SemiBold),
    Font(R.font.overpass_bold, FontWeight.Bold),
)

private val Type = Typography().run {
    fun TextStyle.ours() = copy(fontFamily = Overpass)
    Typography(
        displayLarge.ours(), displayMedium.ours(), displaySmall.ours(),
        headlineLarge.ours(), headlineMedium.ours(), headlineSmall.ours(),
        titleLarge.ours(), titleMedium.ours(), titleSmall.ours(),
        bodyLarge.ours(), bodyMedium.ours(), bodySmall.ours(),
        labelLarge.ours(), labelMedium.ours(), labelSmall.ours(),
    )
}

@Composable
fun ShashaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Dark, typography = Type) {
        if (rememberIsTv()) {
            // Nothing is touched on a TV: no invisible room around buttons, so the focus outline fits them.
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp, content = content)
        } else {
            content()
        }
    }
}
