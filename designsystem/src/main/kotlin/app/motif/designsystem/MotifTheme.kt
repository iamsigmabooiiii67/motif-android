package app.motif.designsystem

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Black keeps the dark palette's foregrounds over a pure black canvas. */
public enum class ThemeMode { System, Light, Dark, Black }

/** Uses wallpaper colors on Android 12 and later when [dynamic] is enabled. */
@Composable
public fun MotifTheme(
    mode: ThemeMode = ThemeMode.System,
    dynamic: Boolean = false,
    content: @Composable () -> Unit,
): Unit {
    val dark = when (mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark, ThemeMode.Black -> true
    }
    val palette = if (dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val context = LocalContext.current
        remember(context, LocalConfiguration.current, dark) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
    } else {
        if (dark) DarkColors else LightColors
    }
    val colors = if (mode == ThemeMode.Black) remember(palette) { palette.onBlack() } else palette

    MaterialTheme(
        colorScheme = colors,
        typography = MotifTypography,
        shapes = MotifShapes,
        motionScheme = MotionScheme.expressive(),
    ) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

internal val Ink = Color(0xFF191A17)
internal val Tangerine = Color(0xFFFF702D)
internal val Citrus = Color(0xFFE3F264)
internal val Bone = Color(0xFFFFF4D9)

private val Paper = Color(0xFFFBF8EF)
private val Charcoal = Color(0xFF141512)
private val BurntOrange = Color(0xFFA73500)
private val Apricot = Color(0xFFFF995F)

private val LightColors = lightColorScheme(
    primary = BurntOrange,
    onPrimary = Color.White,
    primaryContainer = Tangerine,
    onPrimaryContainer = Color(0xFF291105),
    inversePrimary = Apricot,
    secondary = Color(0xFF505900),
    onSecondary = Color.White,
    secondaryContainer = Citrus,
    onSecondaryContainer = Color(0xFF202506),
    tertiary = Color(0xFF005951),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFB4EFE2),
    onTertiaryContainer = Color(0xFF002E29),
    background = Paper,
    onBackground = Ink,
    surface = Paper,
    onSurface = Ink,
    surfaceVariant = Color(0xFFEAE4D7),
    onSurfaceVariant = Color(0xFF57544A),
    surfaceBright = Color(0xFFFFFCF5),
    surfaceDim = Color(0xFFE0DAD0),
    surfaceContainerLowest = Color(0xFFFFFEF9),
    surfaceContainerLow = Color(0xFFF7F3E9),
    surfaceContainer = Color(0xFFF1EDE2),
    surfaceContainerHigh = Color(0xFFEDE8DC),
    surfaceContainerHighest = Color(0xFFE7E1D5),
    inverseSurface = Color(0xFF2C2D28),
    inverseOnSurface = Paper,
    outline = Color(0xFF767165),
    outlineVariant = Color(0xFFC9C2B3),
    error = Color(0xFFAD1532),
    onError = Color.White,
    errorContainer = Color(0xFFFFDADF),
    onErrorContainer = Color(0xFF5A0014),
).withFixedColors()

private val DarkColors = darkColorScheme(
    primary = Apricot,
    onPrimary = Color(0xFF371300),
    primaryContainer = Color(0xFF803109),
    onPrimaryContainer = Color(0xFFFFE4D3),
    inversePrimary = BurntOrange,
    secondary = Citrus,
    onSecondary = Color(0xFF272D00),
    secondaryContainer = Color(0xFF434C08),
    onSecondaryContainer = Color(0xFFF0F9A0),
    tertiary = Color(0xFF87DED0),
    onTertiary = Color(0xFF003731),
    tertiaryContainer = Color(0xFF104E47),
    onTertiaryContainer = Color(0xFFBBF5EB),
    background = Charcoal,
    onBackground = Paper,
    surface = Charcoal,
    onSurface = Paper,
    surfaceVariant = Color(0xFF403F38),
    onSurfaceVariant = Color(0xFFCEC9BC),
    surfaceBright = Color(0xFF3B3B35),
    surfaceDim = Color(0xFF10110E),
    surfaceContainerLowest = Color(0xFF0E0F0C),
    surfaceContainerLow = Color(0xFF1C1D19),
    surfaceContainer = Color(0xFF232420),
    surfaceContainerHigh = Color(0xFF2C2D28),
    surfaceContainerHighest = Color(0xFF353630),
    inverseSurface = Color(0xFFE9E5D9),
    inverseOnSurface = Ink,
    outline = Color(0xFFA29F93),
    outlineVariant = Color(0xFF525249),
    error = Color(0xFFFFB2BF),
    onError = Color(0xFF62001A),
    errorContainer = Color(0xFF810D29),
    onErrorContainer = Color(0xFFFFDADF),
).withFixedColors()

private fun ColorScheme.withFixedColors() = copy(
    primaryFixed = Color(0xFFFFDBC4),
    primaryFixedDim = Apricot,
    onPrimaryFixed = Color(0xFF301000),
    onPrimaryFixedVariant = Color(0xFF622000),
    secondaryFixed = Color(0xFFF0F9A0),
    secondaryFixedDim = Citrus,
    onSecondaryFixed = Color(0xFF1B2000),
    onSecondaryFixedVariant = Color(0xFF404900),
    tertiaryFixed = Color(0xFFB4EFE2),
    tertiaryFixedDim = Color(0xFF87DED0),
    onTertiaryFixed = Color(0xFF00201C),
    onTertiaryFixedVariant = Color(0xFF00443D),
)

private fun ColorScheme.onBlack() = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0D0D0D),
    surfaceContainer = Color(0xFF151515),
    surfaceContainerHigh = Color(0xFF1E1E1E),
    surfaceContainerHighest = Color(0xFF292929),
)

private val MotifShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp, 16.dp, 16.dp, 6.dp),
    large = RoundedCornerShape(22.dp, 22.dp, 22.dp, 10.dp),
    largeIncreased = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
    extraLargeIncreased = RoundedCornerShape(40.dp),
    extraExtraLarge = RoundedCornerShape(48.dp),
)

private fun type(
    size: Int,
    leading: Int,
    weight: FontWeight,
    tracking: Float,
    family: FontFamily = FontFamily.SansSerif,
) = TextStyle(
    fontFamily = family,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = leading.sp,
    letterSpacing = tracking.sp,
)

private val MotifTypography = Typography(
    displayLarge = type(56, 60, FontWeight.Black, -2.3f),
    displayMedium = type(46, 50, FontWeight.Black, -1.9f),
    displaySmall = type(38, 42, FontWeight.Black, -1.5f),
    headlineLarge = type(34, 40, FontWeight.ExtraBold, -1.2f),
    headlineMedium = type(29, 35, FontWeight.ExtraBold, -0.9f),
    headlineSmall = type(24, 30, FontWeight.ExtraBold, -0.65f),
    titleLarge = type(22, 28, FontWeight.Bold, -0.5f),
    titleMedium = type(16, 22, FontWeight.Bold, -0.2f),
    titleSmall = type(14, 20, FontWeight.SemiBold, -0.1f),
    bodyLarge = type(16, 24, FontWeight.Normal, 0.05f),
    bodyMedium = type(14, 20, FontWeight.Normal, 0.1f),
    bodySmall = type(12, 17, FontWeight.Normal, 0.15f),
    labelLarge = type(14, 20, FontWeight.Bold, 0.1f),
    labelMedium = type(12, 16, FontWeight.SemiBold, 0.25f),
    labelSmall = type(12, 16, FontWeight.Medium, 0.35f, FontFamily.Monospace),
).run {
    copy(
        displayLargeEmphasized = displayLarge,
        displayMediumEmphasized = displayMedium,
        displaySmallEmphasized = displaySmall,
        headlineLargeEmphasized = headlineLarge.copy(fontWeight = FontWeight.Black),
        headlineMediumEmphasized = headlineMedium.copy(fontWeight = FontWeight.Black),
        headlineSmallEmphasized = headlineSmall.copy(fontWeight = FontWeight.Black),
        titleLargeEmphasized = titleLarge.copy(fontWeight = FontWeight.ExtraBold),
        titleMediumEmphasized = titleMedium.copy(fontWeight = FontWeight.ExtraBold),
        titleSmallEmphasized = titleSmall.copy(fontWeight = FontWeight.Bold),
        bodyLargeEmphasized = bodyLarge.copy(fontWeight = FontWeight.SemiBold),
        bodyMediumEmphasized = bodyMedium.copy(fontWeight = FontWeight.SemiBold),
        bodySmallEmphasized = bodySmall.copy(fontWeight = FontWeight.SemiBold),
        labelLargeEmphasized = labelLarge.copy(fontWeight = FontWeight.ExtraBold),
        labelMediumEmphasized = labelMedium.copy(fontWeight = FontWeight.Bold),
        labelSmallEmphasized = labelSmall.copy(fontWeight = FontWeight.Bold),
    )
}
