package com.silverbp.android.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Android supplies Roboto and the locale-specific CJK fallback. Tabular figures
// keep readings, dates and changing counts aligned without tightening CJK text.
private fun style(size: Int, height: Int, weight: FontWeight) = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = height.sp,
    letterSpacing = 0.sp,
    fontFeatureSettings = "tnum",
)

val Typography = Typography(
    displayLarge = style(64, 70, FontWeight.Bold),
    displayMedium = style(46, 62, FontWeight.Bold),
    displaySmall = style(36, 48, FontWeight.Bold),
    headlineLarge = style(27, 36, FontWeight.Bold),
    headlineMedium = style(24, 36, FontWeight.Bold),
    headlineSmall = style(23, 34, FontWeight.Bold),
    titleLarge = style(20, 28, FontWeight.Bold),
    titleMedium = style(18, 26, FontWeight.Bold),
    titleSmall = style(16, 24, FontWeight.Bold),
    bodyLarge = style(17, 25, FontWeight.Normal),
    bodyMedium = style(15, 22, FontWeight.Normal),
    bodySmall = style(14, 20, FontWeight.Normal),
    labelLarge = style(16, 22, FontWeight.Bold),
    labelMedium = style(15, 22, FontWeight.Medium),
    labelSmall = style(14, 20, FontWeight.Medium),
)
