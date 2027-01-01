package com.luminacam.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Paleta discreta inspirada em apps open-source (grafite neutro + aço suave)
val CameraBlack = Color(0xFF000000)
val CameraBgDeep = Color(0xFF0B0D0F)
val CameraSurface = Color(0xFF14171A)
val CameraSurfaceElevated = Color(0xFF1E2226)
val CameraSurfaceHighest = Color(0xFF282D33)
val CameraBlueDark = Color(0xFF232B31)
val AccentBlue = Color(0xFF94A8B8)
val AccentBlueLight = Color(0xFFB7C6D1)
val AccentYellow = Color(0xFFD9C76A)
val OverlayPillDark = Color(0xB3121518)
val TextPrimary = Color(0xFFECEFF2)
val TextSecondary = Color(0xFF9AA3AB)

private val LuminaDarkColorScheme = darkColorScheme(
    primary = AccentBlue,
    onPrimary = Color(0xFF101418),
    primaryContainer = CameraBlueDark,
    onPrimaryContainer = AccentBlueLight,
    secondary = AccentBlueLight,
    onSecondary = Color(0xFF101418),
    background = CameraBlack,
    onBackground = TextPrimary,
    surface = CameraSurface,
    onSurface = TextPrimary,
    surfaceVariant = CameraSurfaceElevated,
    onSurfaceVariant = TextSecondary
)

private val LuminaShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun LuminaCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LuminaDarkColorScheme,
        shapes = LuminaShapes,
        content = content
    )
}
