package com.pagesnap.scanner.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class AppThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Paper Light"),
    DARK("Obsidian Dark")
}

object ThemePreferenceStore {
    private const val PREFS_NAME = "pagesnap_ui_prefs"
    private const val KEY_THEME = "theme_mode"

    fun load(context: Context): AppThemeMode {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_THEME, AppThemeMode.SYSTEM.name)
        return runCatching { AppThemeMode.valueOf(raw ?: AppThemeMode.SYSTEM.name) }
            .getOrDefault(AppThemeMode.SYSTEM)
    }

    fun save(context: Context, mode: AppThemeMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME, mode.name)
            .apply()
    }
}

// Signature "Obsidian Studio" Dark Palette
private val DarkPalette = darkColorScheme(
    primary = Color(0xFF10B981),
    onPrimary = Color(0xFF042219),
    primaryContainer = Color(0xFF0B3B2E),
    onPrimaryContainer = Color(0xFFA7F3D0),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF052030),
    secondaryContainer = Color(0xFF132A38),
    onSecondaryContainer = Color(0xFFBAE6FD),
    background = Color(0xFF0B1014),
    onBackground = Color(0xFFF3F6F8),
    surface = Color(0xFF121920),
    onSurface = Color(0xFFF3F6F8),
    surfaceVariant = Color(0xFF1B252E),
    onSurfaceVariant = Color(0xFF9AA8B5),
    outline = Color(0xFF2B3945),
    outlineVariant = Color(0xFF1E2933),
    error = Color(0xFFF43F5E),
    errorContainer = Color(0xFF4C0F1D),
    onErrorContainer = Color(0xFFFFD6DE)
)

// Signature "Warm Paper Studio" Light Palette
private val LightPalette = lightColorScheme(
    primary = Color(0xFF0D7A5F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDDF3EB),
    onPrimaryContainer = Color(0xFF05382B),
    secondary = Color(0xFF0F6292),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0F0FA),
    onSecondaryContainer = Color(0xFF073452),
    background = Color(0xFFF6F4EE),
    onBackground = Color(0xFF141A18),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF141A18),
    surfaceVariant = Color(0xFFECE8DF),
    onSurfaceVariant = Color(0xFF56605C),
    outline = Color(0xFFD5CFC3),
    outlineVariant = Color(0xFFE6E1D6),
    error = Color(0xFFD92D4B),
    errorContainer = Color(0xFFFFE5EA),
    onErrorContainer = Color(0xFF6B0F20)
)

private val PageSnapShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private val PageSnapTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 23.sp,
        lineHeight = 29.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.1).sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    )
)

@Composable
fun PageSnapTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (darkTheme) DarkPalette else LightPalette,
        typography = PageSnapTypography,
        shapes = PageSnapShapes,
        content = content
    )
}
