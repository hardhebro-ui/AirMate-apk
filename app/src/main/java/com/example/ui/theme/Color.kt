package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Signature Sunset Gradient Brand Palette (Yellow -> Orange -> Magenta -> Purple -> Indigo)
val SunsetYellow = Color(0xFFFFDC80)
val SunsetGold = Color(0xFFFCAF45)
val SunsetOrange = Color(0xFFF77737)
val SunsetCoral = Color(0xFFF56040)
val SunsetRed = Color(0xFFFD1D1D)
val SunsetMagenta = Color(0xFFE1306C)
val SunsetPink = Color(0xFFC13584)
val SunsetPurple = Color(0xFF833AB4)
val SunsetIndigo = Color(0xFF5851DB)
val SunsetRoyal = Color(0xFF405DE6)

// Accessible dark-mode lifted indigo for text/icons on charcoal surfaces
val SunsetIndigoLight = Color(0xFF9E98FF)

// Soft containers for light & dark themes (restrained tinting so photos/feeds stay central)
val SunsetPinkSoft = Color(0xFFFCE8F3)
val SunsetIndigoSoft = Color(0xFFECEBFF)
val SunsetOrangeSoft = Color(0xFFFFF0E8)
val SunsetPinkContainerDark = Color(0xFF3E182D)
val SunsetOrangeContainerDark = Color(0xFF3B1E14)
val SunsetIndigoContainerDark = Color(0xFF232040)

// Backward-compatible semantic aliases mapped to the Sunset Gradient + Neutral Charcoal system
val SaathTeal = SunsetOrange            // High-contrast warm accent on dark surfaces & rings
val SaathTealDark = SunsetPink          // AA contrast primary on light surfaces & white-text badges (#C13584)
val SaathTealLight = SunsetYellow       // Crisp warm highlight on dark hero backdrops (#FFDC80)
val SaathTealSoft = SunsetPinkSoft

val SaathNavy = Color(0xFF121214)       // Neutral deep charcoal (replaces obsidian navy)
val SaathNavyElevated = Color(0xFF1C1C21)
val SaathNavySurface = Color(0xFF26262D)
val SaathNavyMuted = Color(0xFF5F5F68)

val SaathCoral = SunsetCoral            // #F56040
val SaathAmber = Color(0xFFD97706)      // High-contrast amber for white-icon markers & badges
val SaathBlue = SunsetRoyal             // #405DE6
val SaathPurple = SunsetPurple          // #833AB4
val SaathAvailableGreen = Color(0xFF10B981) // Kept strictly for semantic Available Now / online presence
val SaathRose = SunsetMagenta           // #E1306C

// Accessible light-mode tertiary for text/icons on white
val LightTertiaryAccessible = Color(0xFFC9441E)

// Light Theme Neutral Surfaces (crisp whites & light grays so content stays focal)
val LightBackground = Color(0xFFFAFAFA)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFF2F2F4)
val LightOutline = Color(0xFFDBDBDF)
val LightOutlineVariant = Color(0xFFE9E9EC)
val LightOnSurface = Color(0xFF121214)
val LightOnSurfaceVariant = Color(0xFF5F5F68)

// Dark Theme Neutral Surfaces (charcoal grays so vibrant accents pop without glare)
val DarkBackground = Color(0xFF0D0D0F)
val DarkSurface = Color(0xFF16161A)
val DarkSurfaceVariant = Color(0xFF222228)
val DarkOutline = Color(0xFF34343C)
val DarkOutlineVariant = Color(0xFF2A2A32)
val DarkOnSurface = Color(0xFFF5F5F7)
val DarkOnSurfaceVariant = Color(0xFFA5A5B0)

// Neutral Map Canvas Theme Tokens (keep map subtle beneath sunset markers)
val MapLightBase = Color(0xFFF1F1F3)
val MapLightPark = Color(0xFFD8EBE1)
val MapLightWater = Color(0xFFC8E0F0)
val MapLightRoadMajor = Color(0xFFFFFFFF)
val MapLightRoadMinor = Color(0xFFF7F7F9)
val MapLightBuilding = Color(0xFFE4E4E8)
val MapLightGridLabel = Color(0xFF686873)

val MapDarkBase = Color(0xFF141418)
val MapDarkPark = Color(0xFF182A24)
val MapDarkWater = Color(0xFF142433)
val MapDarkRoadMajor = Color(0xFF2A2A33)
val MapDarkRoadMinor = Color(0xFF1D1D24)
val MapDarkBuilding = Color(0xFF1A1A20)
val MapDarkGridLabel = Color(0xFF838390)
