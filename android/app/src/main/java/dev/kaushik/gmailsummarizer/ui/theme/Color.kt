package dev.kaushik.gmailsummarizer.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** Brand palette: an indigo primary with a teal accent, tuned as Material 3 tonal roles. */
internal val LightColors = lightColorScheme(
    primary = Color(0xFF3A55C8), onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE1FF), onPrimaryContainer = Color(0xFF001257),
    secondary = Color(0xFF5A5D72), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDFE1F9), onSecondaryContainer = Color(0xFF171B2C),
    tertiary = Color(0xFF006A63), onTertiary = Color.White,
    tertiaryContainer = Color(0xFF9EF2E7), onTertiaryContainer = Color(0xFF00201D),
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFAF8FF), onBackground = Color(0xFF1A1B21),
    surface = Color(0xFFFAF8FF), onSurface = Color(0xFF1A1B21),
    surfaceVariant = Color(0xFFE2E1EC), onSurfaceVariant = Color(0xFF45464F),
    outline = Color(0xFF767680), outlineVariant = Color(0xFFC6C5D0),
    inverseSurface = Color(0xFF2F3036), inverseOnSurface = Color(0xFFF1F0F7), inversePrimary = Color(0xFFB8C3FF),
    surfaceDim = Color(0xFFDAD9E0), surfaceBright = Color(0xFFFAF8FF),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF4F2FA),
    surfaceContainer = Color(0xFFEEEDF4), surfaceContainerHigh = Color(0xFFE8E7EF),
    surfaceContainerHighest = Color(0xFFE3E1E9),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFFB8C3FF), onPrimary = Color(0xFF002388),
    primaryContainer = Color(0xFF1B3BAF), onPrimaryContainer = Color(0xFFDDE1FF),
    secondary = Color(0xFFC3C5DD), onSecondary = Color(0xFF2C2F42),
    secondaryContainer = Color(0xFF424659), onSecondaryContainer = Color(0xFFDFE1F9),
    tertiary = Color(0xFF82D5CB), onTertiary = Color(0xFF003733),
    tertiaryContainer = Color(0xFF00504A), onTertiaryContainer = Color(0xFF9EF2E7),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF121318), onBackground = Color(0xFFE3E1E9),
    surface = Color(0xFF121318), onSurface = Color(0xFFE3E1E9),
    surfaceVariant = Color(0xFF45464F), onSurfaceVariant = Color(0xFFC6C5D0),
    outline = Color(0xFF90909A), outlineVariant = Color(0xFF45464F),
    inverseSurface = Color(0xFFE3E1E9), inverseOnSurface = Color(0xFF2F3036), inversePrimary = Color(0xFF3A55C8),
    surfaceDim = Color(0xFF121318), surfaceBright = Color(0xFF38393F),
    surfaceContainerLowest = Color(0xFF0D0E13), surfaceContainerLow = Color(0xFF1A1B21),
    surfaceContainer = Color(0xFF1E1F25), surfaceContainerHigh = Color(0xFF292A2F),
    surfaceContainerHighest = Color(0xFF34343A),
)

/** Status roles Material 3 does not define. Used for delivery success and recoverable warnings. */
@Immutable data class StatusColors(
    val success: Color, val successContainer: Color, val onSuccessContainer: Color,
    val warning: Color, val warningContainer: Color, val onWarningContainer: Color,
)

internal val LightStatus = StatusColors(
    success = Color(0xFF1E7A3C), successContainer = Color(0xFFD3F5DB), onSuccessContainer = Color(0xFF00391A),
    warning = Color(0xFF8A5300), warningContainer = Color(0xFFFFDDB5), onWarningContainer = Color(0xFF2C1700),
)
internal val DarkStatus = StatusColors(
    success = Color(0xFF8CD9A0), successContainer = Color(0xFF16532B), onSuccessContainer = Color(0xFFD3F5DB),
    warning = Color(0xFFFFB95C), warningContainer = Color(0xFF693F00), onWarningContainer = Color(0xFFFFDDB5),
)
