package audio.roomeq.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Scheme = darkColorScheme(
    background = Color(0xFF121416),
    surface = Color(0xFF1C2120),
    surfaceVariant = Color(0xFF2A302E),
    primary = Color(0xFFD7C4A3),
    onPrimary = Color(0xFF1C2120),
    secondary = Color(0xFF9BB0A5),
    onSecondary = Color(0xFF1C2120),
    // Material tertiary: accent for actions that still need the user’s attention.
    tertiary = Color(0xFFE2B657),
    onTertiary = Color(0xFF1C2120),
    tertiaryContainer = Color(0xFF5C4A1E),
    onTertiaryContainer = Color(0xFFFFE8B0),
    onBackground = Color(0xFFE6E1D6),
    onSurface = Color(0xFFE6E1D6),
    onSurfaceVariant = Color(0xFFB7B1A6),
    error = Color(0xFFE7A08A),
    outline = Color(0xFF3E4643),
)

@Composable
fun RoomEqTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, content = content)
}
