package de.mightycoco.fm1flasher

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes

private val LightColors = lightColorScheme(
    primary = Color(0xFF006D77),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFA2EFF4),
    onPrimaryContainer = Color(0xFF004E56),
    secondary = Color(0xFF405F61),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCEE9EA),
    onSecondaryContainer = Color(0xFF26474A),
    tertiary = Color(0xFF8A5032),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDBC9),
    onTertiaryContainer = Color(0xFF67381F),
    background = Color(0xFFF7FAF8),
    onBackground = Color(0xFF181D1D),
    surface = Color(0xFFF7FAF8),
    onSurface = Color(0xFF181D1D),
    surfaceVariant = Color(0xFFDBE5E4),
    onSurfaceVariant = Color(0xFF414B4B),
    outline = Color(0xFF6F7978),
    outlineVariant = Color(0xFFBFC9C8)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFAD79),
    onPrimary = Color(0xFF502400),
    primaryContainer = Color(0xFF71360C),
    onPrimaryContainer = Color(0xFFFFDBC6),
    inversePrimary = Color(0xFF914C1E),
    secondary = Color(0xFFE7BFA6),
    onSecondary = Color(0xFF432B1D),
    secondaryContainer = Color(0xFF5C4130),
    onSecondaryContainer = Color(0xFFFFDCC5),
    tertiary = Color(0xFF88D3D9),
    onTertiary = Color(0xFF00363B),
    tertiaryContainer = Color(0xFF004E56),
    onTertiaryContainer = Color(0xFFA2EFF4),
    background = Color(0xFF141311),
    onBackground = Color(0xFFEAE3DD),
    surface = Color(0xFF141311),
    onSurface = Color(0xFFEAE3DD),
    surfaceVariant = Color(0xFF51453E),
    onSurfaceVariant = Color(0xFFD5C5BB),
    surfaceBright = Color(0xFF3B3835),
    surfaceDim = Color(0xFF141311),
    surfaceContainerLowest = Color(0xFF0F0E0C),
    surfaceContainerLow = Color(0xFF1C1A18),
    surfaceContainer = Color(0xFF23211E),
    surfaceContainerHigh = Color(0xFF2D2A27),
    surfaceContainerHighest = Color(0xFF383430),
    inverseSurface = Color(0xFFEAE3DD),
    inverseOnSurface = Color(0xFF322F2B),
    outline = Color(0xFFA0948B),
    outlineVariant = Color(0xFF51453E)
)

@Composable
internal fun Fm1Theme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(18.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(32.dp)
        ),
        content = content
    )
}
