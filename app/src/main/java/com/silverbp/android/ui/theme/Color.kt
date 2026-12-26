package com.silverbp.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Semantic colors stay consistent even when the user opts into dynamic Material colors. */
@Immutable
data class SilverBpExtendedColors(
    val normal: Color,
    val normalContainer: Color,
    val caution: Color,
    val cautionContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val low: Color,
    val stage1: Color,
    val stage2: Color,
    val crisis: Color,
    val glucose: Color,
    val glucoseContainer: Color,
    val weight: Color,
    val weightContainer: Color,
) {
    val systolic get() = danger
    val diastolic get() = low

    fun metricContainer(tint: Color): Color = when (tint) {
        systolic -> dangerContainer
        glucose -> glucoseContainer
        weight -> weightContainer
        else -> tint.copy(alpha = 0.14f)
    }
}

internal val LightExtendedColors = SilverBpExtendedColors(
    normal = Color(0xFF126948),
    normalContainer = Color(0xFFDEF6EB),
    caution = Color(0xFF8C5800),
    cautionContainer = Color(0xFFFFF0CC),
    danger = Color(0xFFBE3652),
    dangerContainer = Color(0xFFFFE6ED),
    low = Color(0xFF2361BD),
    stage1 = Color(0xFF9B4900),
    stage2 = Color(0xFFAD243F),
    crisis = Color(0xFF842483),
    glucose = Color(0xFF007570),
    glucoseContainer = Color(0xFFD9F5F0),
    weight = Color(0xFF4456B5),
    weightContainer = Color(0xFFE6EAFF),
)

internal val DarkExtendedColors = SilverBpExtendedColors(
    normal = Color(0xFF80E1B6),
    normalContainer = Color(0xFF173E37),
    caution = Color(0xFFFFD181),
    cautionContainer = Color(0xFF49371A),
    danger = Color(0xFFFF97AC),
    dangerContainer = Color(0xFF4B283A),
    low = Color(0xFF8EBCFF),
    stage1 = Color(0xFFFFB681),
    stage2 = Color(0xFFFFA2AE),
    crisis = Color(0xFFF8AAEF),
    glucose = Color(0xFF74DCD1),
    glucoseContainer = Color(0xFF153F44),
    weight = Color(0xFFB1BEFF),
    weightContainer = Color(0xFF2A335B),
)

val LocalSilverBpColors = staticCompositionLocalOf { LightExtendedColors }

// The hero has the same gradient, white content and light status pills in both modes.
val ForgeHeroFrom = Color(0xFF4831B6)
val ForgeHeroMiddle = Color(0xFF6148D4)
val ForgeHeroTo = Color(0xFF6552D1)
val HeroNormalContainer = Color(0xFFE1FAEF)
val HeroButtonText = Color(0xFF4531AE)

// Existing icon and reading call sites follow the selected app theme.
val ForgePrimary: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary

val PremiumGold: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.tertiary

val BpRedSbp: Color
    @Composable @ReadOnlyComposable get() = LocalSilverBpColors.current.systolic

/** A metric's icon identifies the measurement type regardless of its classification. */
object MetricAccent {
    val Bp: Color
        @Composable @ReadOnlyComposable get() = LocalSilverBpColors.current.systolic
    val Glucose: Color
        @Composable @ReadOnlyComposable get() = LocalSilverBpColors.current.glucose
    val Weight: Color
        @Composable @ReadOnlyComposable get() = LocalSilverBpColors.current.weight
}
