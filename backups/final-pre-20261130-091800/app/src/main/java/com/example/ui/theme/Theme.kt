package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = ConnectoCobalt,
    onPrimary = Color.White,
    primaryContainer = ConnectoCobaltSoft,
    onPrimaryContainer = ConnectoCobaltDark,
    secondary = ConnectoTeal,
    onSecondary = Color.White,
    secondaryContainer = ConnectoTealSoft,
    onSecondaryContainer = Color(0xFF115E59),
    tertiary = ConnectoAmber,
    onTertiary = Color.White,
    tertiaryContainer = ConnectoAmberSoft,
    onTertiaryContainer = Color(0xFF92400E),
    background = ConnectoSurface,
    onBackground = ConnectoInk,
    surface = ConnectoWhite,
    onSurface = ConnectoInk,
    surfaceVariant = ConnectoSurfaceVariant,
    onSurfaceVariant = ConnectoSlate,
    outline = ConnectoOutline,
    outlineVariant = ConnectoOutlineStrong,
    error = ConnectoRed,
    onError = Color.White,
    errorContainer = ConnectoRedSoft,
    onErrorContainer = Color(0xFF991B1B),
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = Color(0xFF0A192F),
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = DarkTeal,
    onSecondary = Color(0xFF042F2E),
    secondaryContainer = Color(0xFF134E4A),
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFFFBBF24),
    background = DarkBackground,
    onBackground = Color(0xFFF1F5F9),
    surface = DarkSurface,
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = DarkOutline,
    outlineVariant = Color(0xFF475569),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2),
)

val ConnectoShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun ConnectoTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = ConnectoTypography,
        shapes = ConnectoShapes,
        content = content,
    )
}
