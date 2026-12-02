package cn.raincheck.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Monochrome-first neutral Liquid Glass color palette with a single restrained cool-blue accent.
 * Strictly aligned with iOS `LiquidPalette` and `AccentColor.colorset`.
 */
@Immutable
data class LiquidColors(
    val isDark: Boolean,
    val canvasBackground: Color,
    val elevatedSurface: Color,
    val glassCardSurface: Color,
    val glassCapsuleSurface: Color,
    val subtleSurface: Color,
    val hairline: Color,
    val selectedPillSurface: Color,
    val selectedPillBorder: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val tertiaryText: Color,
    val accent: Color,
    val onAccent: Color,
    val accentFill: Color,
    val accentBorder: Color,
    val accentRowTint: Color,
    val success: Color,
    val successFill: Color,
    val successBorder: Color,
    val warning: Color,
    val warningFill: Color,
    val warningBorder: Color,
    val destructive: Color,
    val destructiveFill: Color,
    val destructiveBorder: Color,
    val darkChromeTrack: Color,
    val darkChromeSelectedPill: Color,
    val darkChromeSelectedForeground: Color,
    val darkChromeCard: Color,
    val darkChromePill: Color,
    val darkChromeGlassCapsule: Color,
    val darkChromeBorder: Color,
    val darkChromeSuccess: Color,
    val darkChromeWarning: Color,
    val darkChromeFailure: Color,
    val darkChromeInfoBlue: Color,
)

private val AccentLight = Color(0xFF1C63C7)
private val AccentDark = Color(0xFF5C9EF5)

private val DarkChromeTrackColor = Color(0x8F000000)
private val DarkChromeSelectedPillColor = Color(0xF2FFFFFF)
private val DarkChromeSelectedForegroundColor = Color(0xFF141414)
private val DarkChromeCardColor = Color(0xEB1A1A1A)
private val DarkChromePillColor = Color(0xDB1A1A1A)
private val DarkChromeGlassCapsuleColor = Color(0xAD1A1A1A)
private val DarkChromeBorderColor = Color(0x38FFFFFF)
private val DarkChromeSuccessColor = Color(0xFF30D158)
private val DarkChromeWarningColor = Color(0xFFFF9F0A)
private val DarkChromeFailureColor = Color(0xFFFF453A)
private val DarkChromeInfoBlueColor = Color(0xFF6BBDFF)

val LightLiquidColors = LiquidColors(
    isDark = false,
    canvasBackground = Color(0xFFF5F5F7),
    elevatedSurface = Color(0xFFFFFFFF),
    glassCardSurface = Color(0xEBFFFFFF),
    glassCapsuleSurface = Color(0xE6FFFFFF),
    subtleSurface = Color(0x0B000000),
    hairline = Color(0x14000000),
    selectedPillSurface = Color(0xFFFFFFFF),
    selectedPillBorder = Color(0x17000000),
    primaryText = Color(0xFF111113),
    secondaryText = Color(0xFF6E6E73),
    tertiaryText = Color(0xFF8E8E93),
    accent = AccentLight,
    onAccent = Color.White,
    accentFill = AccentLight.copy(alpha = 0.10f),
    accentBorder = AccentLight.copy(alpha = 0.22f),
    accentRowTint = AccentLight.copy(alpha = 0.045f),
    success = Color(0xFF178A45),
    successFill = Color(0xFF34C759).copy(alpha = 0.10f),
    successBorder = Color(0xFF34C759).copy(alpha = 0.22f),
    warning = Color(0xFFE67E00),
    warningFill = Color(0xFFFF9500).copy(alpha = 0.10f),
    warningBorder = Color(0xFFFF9500).copy(alpha = 0.24f),
    destructive = Color(0xFFCC2929),
    destructiveFill = Color(0xFFFF3B30).copy(alpha = 0.08f),
    destructiveBorder = Color(0xFFFF3B30).copy(alpha = 0.20f),
    darkChromeTrack = DarkChromeTrackColor,
    darkChromeSelectedPill = DarkChromeSelectedPillColor,
    darkChromeSelectedForeground = DarkChromeSelectedForegroundColor,
    darkChromeCard = DarkChromeCardColor,
    darkChromePill = DarkChromePillColor,
    darkChromeGlassCapsule = DarkChromeGlassCapsuleColor,
    darkChromeBorder = DarkChromeBorderColor,
    darkChromeSuccess = DarkChromeSuccessColor,
    darkChromeWarning = DarkChromeWarningColor,
    darkChromeFailure = DarkChromeFailureColor,
    darkChromeInfoBlue = DarkChromeInfoBlueColor,
)

val DarkLiquidColors = LiquidColors(
    isDark = true,
    canvasBackground = Color(0xFF0A0A0C),
    elevatedSurface = Color(0xFF202020),
    glassCardSurface = Color(0xE01C1C1E),
    glassCapsuleSurface = Color(0xD91C1C1E),
    subtleSurface = Color(0x14FFFFFF),
    hairline = Color(0x24FFFFFF),
    selectedPillSurface = Color(0xFF383838),
    selectedPillBorder = Color(0x38FFFFFF),
    primaryText = Color(0xFFF5F5F7),
    secondaryText = Color(0xFF98989F),
    tertiaryText = Color(0xFF636366),
    accent = AccentDark,
    onAccent = Color.White,
    accentFill = AccentDark.copy(alpha = 0.16f),
    accentBorder = AccentDark.copy(alpha = 0.30f),
    accentRowTint = AccentDark.copy(alpha = 0.08f),
    success = Color(0xFF47D67A),
    successFill = Color(0xFF30D158).copy(alpha = 0.16f),
    successBorder = Color(0xFF30D158).copy(alpha = 0.32f),
    warning = Color(0xFFFF9F0A),
    warningFill = Color(0xFFFF9F0A).copy(alpha = 0.16f),
    warningBorder = Color(0xFFFF9F0A).copy(alpha = 0.34f),
    destructive = Color(0xFFFF7066),
    destructiveFill = Color(0xFFFF453A).copy(alpha = 0.15f),
    destructiveBorder = Color(0xFFFF453A).copy(alpha = 0.32f),
    darkChromeTrack = DarkChromeTrackColor,
    darkChromeSelectedPill = DarkChromeSelectedPillColor,
    darkChromeSelectedForeground = DarkChromeSelectedForegroundColor,
    darkChromeCard = DarkChromeCardColor,
    darkChromePill = DarkChromePillColor,
    darkChromeGlassCapsule = DarkChromeGlassCapsuleColor,
    darkChromeBorder = DarkChromeBorderColor,
    darkChromeSuccess = DarkChromeSuccessColor,
    darkChromeWarning = DarkChromeWarningColor,
    darkChromeFailure = DarkChromeFailureColor,
    darkChromeInfoBlue = DarkChromeInfoBlueColor,
)

/**
 * Spatial metrics matching iOS `LiquidMetrics`.
 */
object LiquidMetrics {
    val cornerRadiusCard: Dp = 24.dp
    val cornerRadiusBanner: Dp = 18.dp
    val cornerRadiusControl: Dp = 14.dp
    val cornerRadiusTrace: Dp = 12.dp
    val cornerRadiusSnippet: Dp = 8.dp
    val pageHorizontalPadding: Dp = 20.dp
    val sectionSpacing: Dp = 20.dp
    val cardPadding: Dp = 18.dp

    val buttonHorizontalPadding: Dp = 24.dp
    val buttonCompactHorizontalPadding: Dp = 18.dp
    val buttonVerticalPadding: Dp = 12.dp
    val buttonMinWidth: Dp = 112.dp
    val buttonMinHeight: Dp = 46.dp

    val dockControlMinHeight: Dp = 40.dp
    val dockItemMinWidth: Dp = 48.dp
    val dockItemMinHeight: Dp = 34.dp
    val scrollBottomPadding: Dp = 104.dp
    val sheetScrollBottomPadding: Dp = 28.dp
    val hairlineWidth: Dp = 0.75.dp
}

private val LightColorScheme = lightColorScheme(
    primary = AccentLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE9FA),
    onPrimaryContainer = Color(0xFF0A2854),
    secondary = Color(0xFF525257),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE9E9EC),
    onSecondaryContainer = Color(0xFF1C1C1E),
    tertiary = Color(0xFF6E6E73),
    onTertiary = Color.White,
    background = Color(0xFFF5F5F7),
    onBackground = Color(0xFF111113),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111113),
    surfaceVariant = Color(0xFFECECEF),
    onSurfaceVariant = Color(0xFF6E6E73),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8F8FA),
    surfaceContainer = Color(0xFFF5F5F7),
    surfaceContainerHigh = Color(0xFFEFEFF2),
    surfaceContainerHighest = Color(0xFFE5E5EA),
    outline = Color(0x2E000000),
    outlineVariant = Color(0x14000000),
    error = Color(0xFFCC2929),
    onError = Color.White,
)

private val DarkColorScheme = darkColorScheme(
    primary = AccentDark,
    onPrimary = Color(0xFF08224A),
    primaryContainer = Color(0xFF173664),
    onPrimaryContainer = Color(0xFFDCE9FA),
    secondary = Color(0xFF98989F),
    onSecondary = Color(0xFF1C1C1E),
    secondaryContainer = Color(0xFF2C2C2E),
    onSecondaryContainer = Color(0xFFF5F5F7),
    tertiary = Color(0xFF8E8E93),
    onTertiary = Color(0xFF1C1C1E),
    background = Color(0xFF0A0A0C),
    onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF202020),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFF98989F),
    surfaceContainerLowest = Color(0xFF0A0A0C),
    surfaceContainerLow = Color(0xFF161618),
    surfaceContainer = Color(0xFF1C1C1E),
    surfaceContainerHigh = Color(0xFF242426),
    surfaceContainerHighest = Color(0xFF2C2C2E),
    outline = Color(0x3DFFFFFF),
    outlineVariant = Color(0x24FFFFFF),
    error = Color(0xFFFF7066),
    onError = Color(0xFF420A07),
)

private val RainCheckTypography = Typography(
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
    ),
)

fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

fun TextStyle.monospaced(): TextStyle = copy(
    fontFamily = FontFamily.Monospace,
    fontFeatureSettings = "tnum",
)

val LocalLiquidColors = staticCompositionLocalOf { LightLiquidColors }

object LiquidTheme {
    val colors: LiquidColors
        @Composable get() = LocalLiquidColors.current
}

object RainCheckTheme {
    val colors: LiquidColors
        @Composable get() = LocalLiquidColors.current
}

@Composable
fun RainCheckTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val liquidColors = if (darkTheme) DarkLiquidColors else LightLiquidColors
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    CompositionLocalProvider(LocalLiquidColors provides liquidColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = RainCheckTypography,
            content = content,
        )
    }
}
