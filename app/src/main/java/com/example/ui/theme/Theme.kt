package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class TelemetryColors(
    val create: Color,
    val modify: Color,
    val movedTo: Color,
    val delete: Color,
    val verify: Color,
    val tag: Color,
    val lifecycle: Color,
    val borderSubtle: Color
)

val LocalTelemetryColors = staticCompositionLocalOf {
    TelemetryColors(
        create = SignalEmeraldDark,
        modify = SignalAmberDark,
        movedTo = SignalSkyDark,
        delete = SignalCoralDark,
        verify = TealLuminous,
        tag = SignalVioletDark,
        lifecycle = SignalIndigoDark,
        borderSubtle = SlateBorder
    )
}

private val DarkColorScheme = darkColorScheme(
    primary = TealLuminous,
    onPrimary = Color(0xFF042F2E),
    primaryContainer = TealContainerDark,
    onPrimaryContainer = TealLuminous,
    secondary = CobaltTelemetry,
    onSecondary = Color(0xFF08203E),
    secondaryContainer = CobaltContainerDark,
    onSecondaryContainer = CobaltTelemetry,
    tertiary = SignalVioletDark,
    onTertiary = Color(0xFF1E103A),
    background = SlateVoid,
    onBackground = ChalkText,
    surface = SlateSurface,
    onSurface = ChalkText,
    surfaceVariant = SlateSurfaceElevated,
    onSurfaceVariant = MutedSlateText,
    surfaceContainerLowest = SlateVoid,
    surfaceContainerLow = SlateSurface,
    surfaceContainer = SlateSurfaceElevated,
    surfaceContainerHigh = SlateSurfaceHigh,
    surfaceContainerHighest = Color(0xFF27364B),
    outline = SlateBorder,
    outlineVariant = Color(0xFF1C2839),
    error = SignalCoralDark,
    onError = Color(0xFF450A0A)
)

private val LightColorScheme = lightColorScheme(
    primary = TealPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = TealContainerLight,
    onPrimaryContainer = Color(0xFF042F2E),
    secondary = CobaltLight,
    onSecondary = Color.White,
    secondaryContainer = CobaltContainerLight,
    onSecondaryContainer = Color(0xFF1E3A8A),
    tertiary = SignalVioletLight,
    onTertiary = Color.White,
    background = LabBackground,
    onBackground = InkPrimary,
    surface = LabSurface,
    onSurface = InkPrimary,
    surfaceVariant = LabSurfaceHigh,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = LabSurface,
    surfaceContainerLow = LabSurfaceElevated,
    surfaceContainer = LabSurface,
    surfaceContainerHigh = LabSurfaceHigh,
    surfaceContainerHighest = Color(0xFFE0E7F1),
    outline = LabBorder,
    outlineVariant = Color(0xFFE2E8F0),
    error = SignalCoralLight,
    onError = Color.White
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun ApkCaptureTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val telemetryColors = if (darkTheme) {
        TelemetryColors(
            create = SignalEmeraldDark,
            modify = SignalAmberDark,
            movedTo = SignalSkyDark,
            delete = SignalCoralDark,
            verify = TealLuminous,
            tag = SignalVioletDark,
            lifecycle = SignalIndigoDark,
            borderSubtle = SlateBorder
        )
    } else {
        TelemetryColors(
            create = SignalEmeraldLight,
            modify = SignalAmberLight,
            movedTo = SignalSkyLight,
            delete = SignalCoralLight,
            verify = TealPrimaryLight,
            tag = SignalVioletLight,
            lifecycle = SignalIndigoLight,
            borderSubtle = LabBorder
        )
    }

    CompositionLocalProvider(LocalTelemetryColors provides telemetryColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    ApkCaptureTheme(darkTheme = darkTheme, content = content)
}
