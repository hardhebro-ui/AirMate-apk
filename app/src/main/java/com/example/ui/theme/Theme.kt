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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val SaathLightColorScheme = lightColorScheme(
    primary = SunsetPink,                      // #C13584 (~5.4:1 on white & with white text)
    onPrimary = Color.White,
    primaryContainer = SunsetPinkSoft,
    onPrimaryContainer = Color(0xFF5B123C),
    secondary = SunsetIndigo,                  // #5851DB (~5.7:1 on white & with white text)
    onSecondary = Color.White,
    secondaryContainer = SunsetIndigoSoft,
    onSecondaryContainer = Color(0xFF221D66),
    tertiary = LightTertiaryAccessible,        // Accessible warm coral-orange on white
    onTertiary = Color.White,
    tertiaryContainer = SunsetOrangeSoft,
    onTertiaryContainer = Color(0xFF6B210B),
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant
)

private val SaathDarkColorScheme = darkColorScheme(
    primary = SunsetOrange,                    // #F77737 (~7.0:1 with #121214, ~6.5:1 on #16161A)
    onPrimary = SaathNavy,
    primaryContainer = SunsetOrangeContainerDark,
    onPrimaryContainer = SunsetYellow,
    secondary = SunsetIndigoLight,             // High-contrast indigo tint on dark charcoal
    onSecondary = SaathNavy,
    secondaryContainer = SunsetIndigoContainerDark,
    onSecondaryContainer = Color(0xFFE6E4FF),
    tertiary = SunsetGold,                     // #FCAF45 (~10.7:1 with #121214)
    onTertiary = SaathNavy,
    tertiaryContainer = SunsetPinkContainerDark,
    onTertiaryContainer = Color(0xFFFFD6E7),
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant
)

val SaathShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

/**
 * Reusable sunset gradient brushes reserved for focal accents: logos, avatar/story rings,
 * primary call-to-action controls, and subtle media placeholders.
 */
object SaathGradients {
    val signature: Brush = Brush.linearGradient(
        colors = listOf(
            SunsetYellow,
            SunsetGold,
            SunsetOrange,
            SunsetMagenta,
            SunsetPink,
            SunsetPurple,
            SunsetIndigo
        )
    )

    val storyRing: Brush = Brush.linearGradient(
        colors = listOf(
            SunsetGold,
            SunsetOrange,
            SunsetMagenta,
            SunsetPink,
            SunsetPurple
        )
    )

    val cta: Brush = Brush.linearGradient(
        colors = listOf(
            SunsetCoral,
            SunsetMagenta,
            SunsetPurple,
            SunsetIndigo
        )
    )

    val softHeader: Brush = Brush.linearGradient(
        colors = listOf(
            Color(0xFF1A1423),
            Color(0xFF2D192D),
            Color(0xFF16161A)
        )
    )
}

data class SaathExtendedColors(
    val isDark: Boolean,
    val availableGreen: Color,
    val navySurface: Color,
    val tealAccent: Color,
    val coralAccent: Color,
    val amberAccent: Color,
    val brandMagenta: Color = SunsetMagenta,
    val brandPurple: Color = SunsetPurple,
    val brandIndigo: Color = SunsetIndigo,
    val brandGold: Color = SunsetGold,
    val brandOrange: Color = SunsetOrange,
    val brandBadge: Color = SunsetRed,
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
        tealAccent = SunsetPink,
        coralAccent = SunsetCoral,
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
            tealAccent = SunsetOrange,
            coralAccent = SunsetCoral,
            amberAccent = SunsetGold,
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
            tealAccent = SunsetPink,
            coralAccent = SunsetCoral,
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
