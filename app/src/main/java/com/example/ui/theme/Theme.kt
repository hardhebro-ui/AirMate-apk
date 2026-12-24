package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val SaathLightColorScheme = lightColorScheme(
    primary = SaathTealDark,
    onPrimary = Color.White,
    primaryContainer = SaathTealSoft,
    onPrimaryContainer = SaathNavy,
    secondary = SaathNavy,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1E9F0),
    onSecondaryContainer = SaathNavy,
    tertiary = SaathCoral,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE6E2),
    onTertiaryContainer = Color(0xFF5D140A),
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightOutline,
    outlineVariant = Color(0xFFE2E9EF)
)

private val SaathDarkColorScheme = darkColorScheme(
    primary = SaathTeal,
    onPrimary = SaathNavy,
    primaryContainer = Color(0xFF0A3A3A),
    onPrimaryContainer = SaathTealLight,
    secondary = SaathTealLight,
    onSecondary = SaathNavy,
    secondaryContainer = SaathNavySurface,
    onSecondaryContainer = DarkOnSurface,
    tertiary = SaathCoral,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF4F1D17),
    onTertiaryContainer = Color(0xFFFFCAC2),
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = DarkOutline,
    outlineVariant = DarkOutline.copy(alpha = 0.65f)
)

val SaathShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

data class SaathExtendedColors(
    val isDark: Boolean,
    val availableGreen: Color,
    val navySurface: Color,
    val tealAccent: Color,
    val coralAccent: Color,
    val amberAccent: Color,
    val mapBase: Color,
    val mapPark: Color,
    val mapWater: Color,
    val mapRoadMajor: Color,
    val mapRoadMinor: Color,
    val mapBuilding: Color,
    val mapLabel: Color
)

val LocalSaathColors = staticCompositionLocalOf {
    SaathExtendedColors(
        isDark = false,
        availableGreen = SaathAvailableGreen,
        navySurface = SaathNavy,
        tealAccent = SaathTeal,
        coralAccent = SaathCoral,
        amberAccent = SaathAmber,
        mapBase = MapLightBase,
        mapPark = MapLightPark,
        mapWater = MapLightWater,
        mapRoadMajor = MapLightRoadMajor,
        mapRoadMinor = MapLightRoadMinor,
        mapBuilding = MapLightBuilding,
        mapLabel = MapLightGridLabel
    )
}

@Composable
fun SaathTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) SaathDarkColorScheme else SaathLightColorScheme
    val extendedColors = if (darkTheme) {
        SaathExtendedColors(
            isDark = true,
            availableGreen = SaathAvailableGreen,
            navySurface = SaathNavyElevated,
            tealAccent = SaathTeal,
            coralAccent = SaathCoral,
            amberAccent = SaathAmber,
            mapBase = MapDarkBase,
            mapPark = MapDarkPark,
            mapWater = MapDarkWater,
            mapRoadMajor = MapDarkRoadMajor,
            mapRoadMinor = MapDarkRoadMinor,
            mapBuilding = MapDarkBuilding,
            mapLabel = MapDarkGridLabel
        )
    } else {
        SaathExtendedColors(
            isDark = false,
            availableGreen = SaathAvailableGreen,
            navySurface = SaathNavy,
            tealAccent = SaathTealDark,
            coralAccent = SaathCoral,
            amberAccent = SaathAmber,
            mapBase = MapLightBase,
            mapPark = MapLightPark,
            mapWater = MapLightWater,
            mapRoadMajor = MapLightRoadMajor,
            mapRoadMinor = MapLightRoadMinor,
            mapBuilding = MapLightBuilding,
            mapLabel = MapLightGridLabel
        )
    }

    CompositionLocalProvider(LocalSaathColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = SaathTypography,
            shapes = SaathShapes,
            content = content
        )
    }
}
