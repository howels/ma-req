// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Plot and launcher accents aligned with [Scheme.primary]. */
val RoomEqOrange = Color(0xFFFF8F3F)
private val RoomEqOrangeDim = Color(0xFFE8782E)
private val RoomEqOnOrange = Color(0xFF1A1008)

private val Scheme = darkColorScheme(
    background = Color(0xFF121416),
    surface = Color(0xFF1C2120),
    surfaceVariant = Color(0xFF2A302E),
    primary = RoomEqOrange,
    onPrimary = RoomEqOnOrange,
    primaryContainer = Color(0xFF5C3418),
    onPrimaryContainer = Color(0xFFFFDCC3),
    secondary = Color(0xFF9BB0A5),
    onSecondary = Color(0xFF1C2120),
    secondaryContainer = Color(0xFF3A4540),
    onSecondaryContainer = Color(0xFFD0E0D8),
    tertiary = RoomEqOrangeDim,
    onTertiary = RoomEqOnOrange,
    tertiaryContainer = Color(0xFF5C3418),
    onTertiaryContainer = Color(0xFFFFDCC3),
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