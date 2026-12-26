package com.silverbp.android.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.silverbp.android.settings.AppThemeMode

// The reference uses three surface levels: page, card and inset. Reuse them for
// the corresponding Material tiers so default components share the same palette.
internal val LightColorScheme = with(LightExtendedColors) {
    val page = Color(0xFFF5F5FB)
    val card = Color(0xFFFFFFFF)
    val inset = Color(0xFFEFEEFA)
    val ink = Color(0xFF202037)
    val indigo = Color(0xFF503AC5)
    lightColorScheme(
        primary = indigo,
        onPrimary = card,
        primaryContainer = Color(0xFFEAE6FF),
        onPrimaryContainer = indigo,
        secondary = normal,
        onSecondary = card,
        secondaryContainer = normalContainer,
        onSecondaryContainer = normal,
        tertiary = caution,
        onTertiary = card,
        tertiaryContainer = cautionContainer,
        onTertiaryContainer = caution,
        background = page,
        onBackground = ink,
        surface = card,
        onSurface = ink,
        surfaceVariant = inset,
        onSurfaceVariant = Color(0xFF575B72),
        surfaceTint = indigo,
        surfaceDim = inset,
        surfaceBright = card,
        surfaceContainerLowest = card,
        surfaceContainerLow = card,
        surfaceContainer = card,
        surfaceContainerHigh = inset,
        surfaceContainerHighest = inset,
        outline = Color(0xFF777A92),
        outlineVariant = Color(0xFFE3E4EF),
        error = danger,
        onError = card,
        errorContainer = dangerContainer,
        onErrorContainer = danger,
        inverseSurface = Color(0xFF1E2030),
        inverseOnSurface = Color(0xFFF5F4FF),
        inversePrimary = Color(0xFFC2B6FF),
    )
}

internal val DarkColorScheme = with(DarkExtendedColors) {
    val page = Color(0xFF12131F)
    val card = Color(0xFF1E2030)
    val inset = Color(0xFF2A2B40)
    val ink = Color(0xFFF5F4FF)
    val indigo = Color(0xFFC2B6FF)
    darkColorScheme(
        primary = indigo,
        onPrimary = Color(0xFF291A6F),
        primaryContainer = Color(0xFF393260),
        onPrimaryContainer = indigo,
        secondary = normal,
        onSecondary = normalContainer,
        secondaryContainer = normalContainer,
        onSecondaryContainer = normal,
        tertiary = caution,
        onTertiary = cautionContainer,
        tertiaryContainer = cautionContainer,
        onTertiaryContainer = caution,
        background = page,
        onBackground = ink,
        surface = card,
        onSurface = ink,
        surfaceVariant = inset,
        onSurfaceVariant = Color(0xFFBEC2D9),
        surfaceTint = indigo,
        surfaceDim = page,
        surfaceBright = inset,
        surfaceContainerLowest = page,
        surfaceContainerLow = card,
        surfaceContainer = card,
        surfaceContainerHigh = inset,
        surfaceContainerHighest = inset,
        outline = Color(0xFF959AB4),
        outlineVariant = Color(0xFF36394F),
        error = danger,
        onError = dangerContainer,
        errorContainer = dangerContainer,
        onErrorContainer = danger,
        inverseSurface = Color(0xFFFFFFFF),
        inverseOnSurface = Color(0xFF202037),
        inversePrimary = Color(0xFF503AC5),
    )
}

@Composable
fun SilverBpTheme(
    themeMode: AppThemeMode = AppThemeMode.Dark,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        AppThemeMode.System -> isSystemInDarkTheme()
        AppThemeMode.Light -> false
        AppThemeMode.Dark -> true
    }

    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    // MainActivity calls enableEdgeToEdge(), which otherwise keys the system-bar
    // icon color off the *device* theme. Drive it from the *app* theme instead,
    // so light mode gets dark status/nav icons (and vice-versa) regardless of the
    // phone's setting — without this they go invisible when the two disagree.
    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(darkTheme) {
            val window = view.context.findActivity()?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
            onDispose {}
        }
    }

    val extendedColors = if (darkTheme) DarkExtendedColors else LightExtendedColors
    CompositionLocalProvider(LocalSilverBpColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = AppShapes,
            typography = Typography,
            content = content,
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
