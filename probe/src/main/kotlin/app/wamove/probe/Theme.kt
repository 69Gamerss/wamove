package app.wamove.probe

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// "tertiary" means "works" and is used for nothing else.
private val Light = lightColorScheme(
    primary = Color(0xFF1D4ED8),
    onPrimary = Color.White,
    secondaryContainer = Color(0xFFDBE6FE),
    onSecondaryContainer = Color(0xFF1E3A8A),
    tertiary = Color(0xFF15803D),
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF8FAFC),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainer = Color(0xFFE6EDFB),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFFCBD5E1),
    error = Color(0xFFB91C1C),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF93B4FD),
    onPrimary = Color(0xFF0F172A),
    secondaryContainer = Color(0xFF263B68),
    onSecondaryContainer = Color(0xFFDBE6FE),
    tertiary = Color(0xFF4ADE80),
    background = Color(0xFF0F172A),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF0F172A),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFFA9B6C8),
    surfaceContainer = Color(0xFF1C2A47),
    outline = Color(0xFF7487A3),
    outlineVariant = Color(0xFF33415C),
    error = Color(0xFFFCA5A5),
)

@Composable
fun WaMoveTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
