package com.silverbp.android.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silverbp.android.core.BpCategory
import com.silverbp.android.core.GlucoseCategory
import com.silverbp.android.core.WeightCategory
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.statusFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SilverBpThemeTest {
    @Test fun typographyKeepsReadingsTabularAndLabelsLegible() {
        with(Typography) {
            assertEquals(64.sp, displayLarge.fontSize)
            assertEquals(17.sp, bodyLarge.fontSize)
            listOf(
                displayLarge, displayMedium, displaySmall, headlineLarge, headlineMedium, headlineSmall,
                titleLarge, titleMedium, titleSmall, bodyLarge, bodyMedium, bodySmall, labelLarge, labelMedium, labelSmall,
            ).forEach {
                assertEquals(FontFamily.Default, it.fontFamily)
                assertTrue(it.fontSize >= 14.sp)
                assertEquals("tnum", it.fontFeatureSettings)
            }
        }
        assertTrue(AppSpacing.touchTarget >= 48.dp)
        assertTrue(AppSpacing.buttonHeight >= AppSpacing.touchTarget)
    }

    @Test fun materialAndSemanticPairsMeetTextContrastInBothThemes() {
        for ((scheme, colors) in listOf(LightColorScheme to LightExtendedColors, DarkColorScheme to DarkExtendedColors)) {
            with(scheme) {
                assertLegible(onBackground, background)
                assertLegible(onSurface, surface)
                assertLegible(onSurfaceVariant, surfaceVariant)
                assertLegible(onPrimary, primary)
                assertLegible(onPrimaryContainer, primaryContainer)
                assertLegible(onErrorContainer, errorContainer)
                assertLegible(onTertiaryContainer, tertiaryContainer)
            }
            ReadingStatus.entries.forEach { status ->
                assertLegible(status.foreground(colors), status.container(colors))
                assertLegible(status.foreground(colors), scheme.surface)
            }
            listOf(colors.systolic, colors.glucose, colors.weight).forEach { tint ->
                assertLegible(tint, colors.metricContainer(tint))
            }
        }
        assertLegible(LightExtendedColors.normal, HeroNormalContainer)
        listOf(ForgeHeroFrom, ForgeHeroMiddle, ForgeHeroTo).forEach { assertLegible(Color.White, it) }
    }

    @Test fun categoriesKeepTheirStatusAcrossMetrics() {
        assertEquals(ReadingStatus.Normal, statusFor(BpCategory.Normal))
        assertEquals(ReadingStatus.Normal, statusFor(GlucoseCategory.Normal))
        assertEquals(ReadingStatus.Normal, statusFor(WeightCategory.Normal))
        assertEquals(ReadingStatus.Caution, statusFor(BpCategory.Elevated))
        assertEquals(ReadingStatus.Caution, statusFor(GlucoseCategory.Elevated))
        assertEquals(ReadingStatus.Caution, statusFor(WeightCategory.Overweight))
        assertEquals(ReadingStatus.High, statusFor(GlucoseCategory.High))
        assertEquals(ReadingStatus.High, statusFor(WeightCategory.Obese))
        assertEquals(ReadingStatus.Stage1, statusFor(BpCategory.Stage1))
        assertEquals(ReadingStatus.Stage2, statusFor(BpCategory.Stage2))
        assertEquals(ReadingStatus.Crisis, statusFor(BpCategory.HypertensiveCrisis))
        assertEquals(ReadingStatus.Crisis, statusFor(GlucoseCategory.VeryLow))
        assertEquals(ReadingStatus.Low, statusFor(BpCategory.Hypotension))
        assertEquals(ReadingStatus.Low, statusFor(GlucoseCategory.Low))
        assertEquals(ReadingStatus.Low, statusFor(WeightCategory.Underweight))
    }

    private fun assertLegible(foreground: Color, background: Color) {
        val a = foreground.luminance()
        val b = background.luminance()
        val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("Contrast $ratio for $foreground on $background", ratio >= 4.5f)
    }
}
