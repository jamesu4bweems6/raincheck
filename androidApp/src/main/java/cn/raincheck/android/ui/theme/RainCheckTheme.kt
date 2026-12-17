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

@Immutable
data class LiquidColors(
    val isDark: Boolean,
    val canvasBackground: Color,
    val elevatedSurface: Color,
    val glassCardSurface: Color,
    val glassCapsuleSurface: Color,
    val subtleSurface: Color,
    val hairline: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val tertiaryText: Color,
    val accent: Color,
    val onAccent: Color,
    val accentFill: Color,
    val accentBorder: Color,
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
    val darkChromeInfo: Color,
)

private val AccentLight = Color(0xFF075CC9)
private val AccentDark = Color(0xFF8BC2FF)

private val DarkChromeTrackColor = Color(0x8F000000)
private val DarkChromeSelectedPillColor = Color(0xF2FFFFFF)
private val DarkChromeSelectedForegroundColor = Color(0xFF141414)
private val DarkChromeCardColor = Color(0xE61C1C1C)
private val DarkChromePillColor = Color(0xCB1C1C1C)
private val DarkChromeGlassCapsuleColor = Color(0xBD1C1C1C)
private val DarkChromeBorderColor = Color(0x38FFFFFF)
private val DarkChromeSuccessColor = Color(0xFF30D158)
private val DarkChromeWarningColor = Color(0xFFFF9F0A)
private val DarkChromeFailureColor = Color(0xFFFF453A)
private val DarkChromeInfoColor = Color(0xFF98CEFF)

val LightLiquidColors = LiquidColors(
    isDark = false,
    canvasBackground = Color(0xFFF5F5F5),
    elevatedSurface = Color(0xFFFFFFFF),
    glassCardSurface = Color(0xA8FFFFFF),
    glassCapsuleSurface = Color(0xC8FFFFFF),
    subtleSurface = Color(0x0A000000),
    hairline = Color(0x14000000),
    primaryText = Color(0xFF182333),
    secondaryText = Color(0xFF515C6C),
    tertiaryText = Color(0xFF60738C),
    accent = AccentLight,
    onAccent = Color.White,
    accentFill = AccentLight.copy(alpha = 0.09f),
    accentBorder = AccentLight.copy(alpha = 0.22f),
    success = Color(0xFF08725B),
    successFill = Color(0xFF34C759).copy(alpha = 0.10f),
    successBorder = Color(0xFF34C759).copy(alpha = 0.22f),
    warning = Color(0xFFA54B00),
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
    darkChromeInfo = DarkChromeInfoColor,
)

val DarkLiquidColors = LiquidColors(
    isDark = true,
    canvasBackground = Color(0xFF111111),
    elevatedSurface = Color(0xFF202020),
    glassCardSurface = Color(0x99222222),
    glassCapsuleSurface = Color(0xCC222222),
    subtleSurface = Color(0x14FFFFFF),
    hairline = Color(0x24FFFFFF),
    primaryText = Color.White,
    secondaryText = Color(0xFFC7CED7),
    tertiaryText = Color(0xFFA8B0BE),
    accent = AccentDark,
    onAccent = Color(0xFF0E2036),
    accentFill = AccentDark.copy(alpha = 0.10f),
    accentBorder = AccentDark.copy(alpha = 0.30f),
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
    darkChromeInfo = DarkChromeInfoColor,
)

object LiquidMetrics {
    val cornerRadiusCard: Dp = 20.dp
    val cornerRadiusBanner: Dp = 18.dp
    val cornerRadiusControl: Dp = 14.dp
    val cornerRadiusTrace: Dp = 12.dp
    val cornerRadiusSnippet: Dp = 8.dp
    val pageHorizontalPadding: Dp = 20.dp
    val sectionSpacing: Dp = 16.dp
    val cardPadding: Dp = 18.dp

    val buttonHorizontalPadding: Dp = 24.dp
    val buttonCompactHorizontalPadding: Dp = 18.dp
    val buttonVerticalPadding: Dp = 12.dp
    val buttonMinWidth: Dp = 112.dp
    val buttonMinHeight: Dp = 50.dp

    val dockControlMinHeight: Dp = 40.dp
    val dockItemMinWidth: Dp = 48.dp
    val dockItemMinHeight: Dp = 34.dp
    val scrollBottomPadding: Dp = 116.dp
    val sheetScrollBottomPadding: Dp = 28.dp
    val hairlineWidth: Dp = 0.75.dp
}

private val LightColorScheme = lightColorScheme(
    primary = AccentLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDAEBFF),
    onPrimaryContainer = Color(0xFF113767),
    secondary = Color(0xFF555555),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEAEAEA),
    onSecondaryContainer = Color(0xFF1C1C1C),
    tertiary = Color(0xFF515C6C),
    onTertiary = Color.White,
    background = Color(0xFFF5F5F5),
    onBackground = Color(0xFF182333),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF182333),
    surfaceVariant = Color(0xFFECECEC),
    onSurfaceVariant = Color(0xFF515C6C),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF9F9F9),
    surfaceContainer = Color(0xFFF5F5F5),
    surfaceContainerHigh = Color(0xFFF0F0F0),
    surfaceContainerHighest = Color(0xFFE5E5E5),
    outline = Color(0x2E000000),
    outlineVariant = Color(0x14000000),
    error = Color(0xFFCC2929),
    onError = Color.White,
)

private val DarkColorScheme = darkColorScheme(
    primary = AccentDark,
    onPrimary = Color(0xFF0B2445),
    primaryContainer = Color(0xFF173D72),
    onPrimaryContainer = Color(0xFFDAEBFF),
    secondary = Color(0xFFC7CED7),
    onSecondary = Color(0xFF1C1C1C),
    secondaryContainer = Color(0xFF2C2C2C),
    onSecondaryContainer = Color(0xFFF5F5F5),
    tertiary = Color(0xFF60738C),
    onTertiary = Color(0xFF1C1C1C),
    background = Color(0xFF111111),
    onBackground = Color(0xFFF5F5F5),
    surface = Color(0xFF202020),
    onSurface = Color(0xFFF5F5F5),
    surfaceVariant = Color(0xFF2C2C2C),
    onSurfaceVariant = Color(0xFFC7CED7),
    surfaceContainerLowest = Color(0xFF111111),
    surfaceContainerLow = Color(0xFF0E2036),
    surfaceContainer = Color(0xFF1C1C1C),
    surfaceContainerHigh = Color(0xFF242424),
    surfaceContainerHighest = Color(0xFF2C2C2C),
    outline = Color(0x3DFFFFFF),
    outlineVariant = Color(0x24FFFFFF),
    error = Color(0xFFFF7066),
    onError = Color(0xFF420A07),
)

private val RainCheckTypography = Typography(
    headlineLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 27.sp,
        lineHeight = 38.sp,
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
