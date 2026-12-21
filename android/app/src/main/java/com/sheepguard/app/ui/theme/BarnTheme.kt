package com.sheepguard.app.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import com.sheepguard.app.data.AppThemeMode

@Immutable
data class BarnColors(
    val isDark: Boolean,
    val canvas: Color,
    val navBg: Color,
    val card: Color,
    val cardAccent: Color,
    val border: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val primary: Color,
    val onPrimary: Color,
    val sky: Color,
    val amber: Color,
    val danger: Color,
    val successTint: Color,
    val successInk: Color,
    val dangerTint: Color,
    val dangerInk: Color
)

val LightBarnColors = BarnColors(
    isDark = false,
    canvas = Color(0xFFF0FDF4),
    navBg = Color(0xFFFFFFFF),
    card = Color(0xFFFFFFFF),
    cardAccent = Color(0xFFE7F7ED),
    border = Color(0xFFBBF7D0),
    textPrimary = Color(0xFF0F2E1A),
    textMuted = Color(0xFF475569),
    primary = Color(0xFF15803D),
    onPrimary = Color(0xFFFFFFFF),
    sky = Color(0xFF0369A1),
    amber = Color(0xFFA16207),
    danger = Color(0xFFDC2626),
    successTint = Color(0xFFDCFCE7),
    successInk = Color(0xFF166534),
    dangerTint = Color(0xFFFEE2E2),
    dangerInk = Color(0xFF991B1B)
)

val DarkBarnColors = BarnColors(
    isDark = true,
    canvas = Color(0xFF09111E),
    navBg = Color(0xFF0E1729),
    card = Color(0xFF131E32),
    cardAccent = Color(0xFF182843),
    border = Color(0xFF273957),
    textPrimary = Color(0xFFF8FAFC),
    textMuted = Color(0xFFCBD5E1),
    primary = Color(0xFF22C55E),
    onPrimary = Color(0xFF052E16),
    sky = Color(0xFF38BDF8),
    amber = Color(0xFFF59E0B),
    danger = Color(0xFFEF4444),
    successTint = Color(0xFF0D2E1D),
    successInk = Color(0xFF86EFAC),
    dangerTint = Color(0xFF3B1219),
    dangerInk = Color(0xFFFCA5A5)
)

val LocalBarnColors = staticCompositionLocalOf { DarkBarnColors }
val LocalReducedMotion = staticCompositionLocalOf { false }

object BarnMotion {
    val pressSpring = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium
    )
    val softSpring = spring<Float>(
        dampingRatio = 0.85f,
        stiffness = Spring.StiffnessMediumLow
    )
}

fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

@Composable
fun BarnGuardTheme(
    themeMode: AppThemeMode = AppThemeMode.AUTO,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.AUTO -> systemDark
    }
    val palette = if (useDark) DarkBarnColors else LightBarnColors

    val ctx = LocalContext.current
    val reducedMotion = remember(ctx) {
        runCatching {
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }

    val colorScheme = if (useDark) {
        darkColorScheme(
            primary = palette.primary,
            onPrimary = palette.onPrimary,
            primaryContainer = palette.successTint,
            onPrimaryContainer = palette.successInk,
            secondary = palette.sky,
            secondaryContainer = palette.cardAccent,
            onSecondaryContainer = palette.textPrimary,
            background = palette.canvas,
            surface = palette.card,
            surfaceVariant = palette.cardAccent,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary,
            onSurfaceVariant = palette.textMuted,
            outline = palette.border,
            error = palette.danger
        )
    } else {
        lightColorScheme(
            primary = palette.primary,
            onPrimary = palette.onPrimary,
            primaryContainer = palette.successTint,
            onPrimaryContainer = palette.successInk,
            secondary = palette.sky,
            secondaryContainer = palette.cardAccent,
            onSecondaryContainer = palette.textPrimary,
            background = palette.canvas,
            surface = palette.card,
            surfaceVariant = palette.cardAccent,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary,
            onSurfaceVariant = palette.textMuted,
            outline = palette.border,
            error = palette.danger
        )
    }

    CompositionLocalProvider(
        LocalBarnColors provides palette,
        LocalReducedMotion provides reducedMotion
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
