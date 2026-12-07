package dev.zapstore.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

// Zapstore Design System v3.13, "Open Shelf" (design/DESIGN.md).
// Raw dark/paper tokens live in Tokens.kt, generated from design/system/tokens.json.
// Screens read semantic colors from ZapTheme.colors so light and dark themes share one grammar.

/** Which theme the app draws. [System] follows Android's night mode. */
enum class ThemeMode {
    System,
    Light,
    Dark,
    ;

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        System -> systemDark
        Light -> false
        Dark -> true
    }

    companion object {
        fun fromStored(value: String?): ThemeMode =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: System
    }
}

/**
 * Semantic colors for the active theme.
 *
 * Dark mode uses the warm stone ladder (#151412 to #36332E). Light mode uses warm paper (#F3F0EB)
 * with white cards (#FFFFFF) for elevated surfaces and stone fills (#E8E4DD / #E4DFD7) for
 * recessed controls, keeping cobalt for actions and WCAG AA contrast across all evidence tones.
 */
@Immutable
data class ZapColors(
    val isDark: Boolean,
    val canvas: Color,
    val surface1: Color,
    val surface2: Color,
    val sheet: Color,
    val elevated: Color,
    val surface3: Color,
    val surface4: Color,
    val activeSegment: Color,
    val line: Color,
    val lineStrong: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val action: Color,
    val actionPressed: Color,
    val actionText: Color,
    val actionTint: Color,
    val actionContainer: Color,
    val onAction: Color,
    val verified: Color,
    val verifiedTint: Color,
    val warning: Color,
    val warningTint: Color,
    val danger: Color,
    val dangerTint: Color,
    val dangerFill: Color,
    val onDangerFill: Color,
    val brand: Color,
    val badge: Color,
    val scrim: Color,
)

val DarkZapColors = ZapColors(
    isDark = true,
    canvas = ZapCanvas,
    surface1 = ZapSurface1,
    surface2 = ZapSurface2,
    sheet = ZapSurface2,
    elevated = ZapSurface2,
    surface3 = ZapSurface3,
    surface4 = ZapSurface4,
    activeSegment = ZapSurface4,
    line = ZapLine,
    lineStrong = ZapLineStrong,
    text = ZapText,
    text2 = ZapText2,
    text3 = ZapText3,
    action = ZapAction,
    actionPressed = ZapActionPressed,
    actionText = ZapActionText,
    actionTint = ZapActionTint,
    actionContainer = ZapActionContainer,
    onAction = ZapOnAction,
    verified = ZapVerified,
    verifiedTint = ZapVerifiedTint,
    warning = ZapWarning,
    warningTint = ZapWarningTint,
    danger = ZapDanger,
    dangerTint = ZapDangerTint,
    dangerFill = ZapDangerFill,
    onDangerFill = ZapOnDangerFill,
    brand = ZapBrand,
    badge = ZapBadge,
    scrim = ZapScrim,
)

val LightZapColors = ZapColors(
    isDark = false,
    canvas = ZapPaper,
    surface1 = ZapPaperCard,
    surface2 = ZapPaper2,
    sheet = ZapPaper,
    elevated = ZapPaperCard,
    surface3 = Color(0xFFE4DFD7),
    surface4 = Color(0xFFC8C2B8),
    activeSegment = ZapPaperCard,
    line = Color(0xFFE2DED7),
    lineStrong = Color(0xFFCCC7BE),
    text = Color(0xFF161513),
    text2 = Color(0xFF524E49),
    text3 = Color(0xFF68625B),
    action = ZapAction,
    actionPressed = ZapActionPressed,
    actionText = ZapActionPressed,
    actionTint = Color(0x1F3570B8),
    actionContainer = Color(0xFFD8E5F4),
    onAction = ZapOnAction,
    verified = Color(0xFF17784C),
    verifiedTint = Color(0x1A17784C),
    warning = Color(0xFF9A5F04),
    warningTint = Color(0x22D98A12),
    danger = Color(0xFFBD302E),
    dangerTint = Color(0x1ABD302E),
    dangerFill = Color(0xFFFBE8E8),
    onDangerFill = Color(0xFF9F2220),
    brand = ZapBrand,
    badge = ZapBadge,
    scrim = Color(0x66000000),
)

val LocalZapColors = staticCompositionLocalOf { DarkZapColors }

object ZapTheme {
    val colors: ZapColors
        @Composable
        @ReadOnlyComposable
        get() = LocalZapColors.current
}

// ---- Size ----
object ZapSize {
    /** Visual height of a button; Material pads it to [touchTarget]. */
    val button = 40.dp
    /** Fields. */
    val control = 44.dp
    /** A sheet's full-width primary action. */
    val controlLarge = 48.dp
    val touchTarget = 48.dp
}

/**
 * Screen width over Android's font size, in dp, under which a row cannot hold its text and a button
 * side by side. A 360 dp phone crosses it one step above the default size; a 411 dp one a step later.
 */
private const val ROOMY_TEXT_WIDTH = 360

/** The person's font size leaves too little width for text beside a button; stack them instead. */
@Composable
@ReadOnlyComposable
fun largeFont(): Boolean {
    val scale = LocalDensity.current.fontScale
    return scale > 1f && LocalConfiguration.current.screenWidthDp / scale < ROOMY_TEXT_WIDTH
}

/** This height at the person's font size, for a box that must hold one line of text. */
@Composable
@ReadOnlyComposable
fun Dp.withFontScale(): Dp = with(LocalDensity.current) { value.sp.toDp() }.coerceAtLeast(this)

// ---- Type ----
// DM Sans, variable wght + opsz. Android does not apply optical sizing on its own,
// so each style pins opsz to its size (axis range 9–40).

@OptIn(ExperimentalTextApi::class)
private fun dmSans(opsz: Float) = FontFamily(
    listOf(400, 500, 600, 700).flatMap { weight ->
        listOf(FontStyle.Normal to R.font.dm_sans, FontStyle.Italic to R.font.dm_sans_italic).map { (fontStyle, res) ->
            Font(
                res,
                weight = FontWeight(weight),
                style = fontStyle,
                variationSettings = FontVariation.Settings(
                    FontVariation.weight(weight),
                    FontVariation.Setting("opsz", opsz.coerceIn(9f, 40f)),
                ),
            )
        }
    },
)

private fun style(size: Number, line: Number, weight: Int, tracking: Double = 0.0) = TextStyle(
    fontFamily = dmSans(size.toFloat()),
    fontWeight = FontWeight(weight),
    fontSize = size.toDouble().sp,
    lineHeight = line.toDouble().sp,
    letterSpacing = tracking.em,
)

private val ZapTypography = Typography(
    displayLarge = style(38.25, 46.75, 600, -0.01), // Display
    displayMedium = style(38.25, 46.75, 600, -0.01),
    displaySmall = style(38.25, 46.75, 600, -0.02), // Figure
    headlineLarge = style(29.75, 38.25, 600, -0.01),
    headlineMedium = style(29.75, 38.25, 600, -0.01), // Headline
    headlineSmall = style(29.75, 36, 600, -0.025), // Title 1: screen titles
    titleLarge = style(23.25, 29.75, 600, -0.015), // Title 2: sheet titles
    titleMedium = style(19, 25.5, 600, -0.015), // Title 4: app name in detail heads
    titleSmall = style(16, 21.25, 600), // Row title
    bodyLarge = style(17, 25.5, 400), // Body
    bodyMedium = style(14.75, 21.25, 400), // Body small
    bodySmall = style(13.75, 19, 400), // Caption
    labelLarge = style(14.75, 21.25, 600), // Button
    labelMedium = style(13.75, 19, 500).copy(fontFeatureSettings = "tnum"), // Evidence
    labelSmall = style(12.75, 17, 600, 0.08), // Label: uppercase at the call site
)

/** Hashes, package ids, npubs: same face, tabular figures. Never monospace. */
val ZapEvidenceStyle: TextStyle = ZapTypography.labelMedium

/** Card and plan titles. */
val ZapTitle3Style: TextStyle = style(21.25, 27.5, 600, -0.015)

private val DarkZapColorScheme = darkColorScheme(
    primary = DarkZapColors.action,
    onPrimary = DarkZapColors.onAction,
    primaryContainer = DarkZapColors.actionContainer,
    onPrimaryContainer = DarkZapColors.actionText,
    inversePrimary = DarkZapColors.actionPressed,
    secondary = DarkZapColors.verified,
    onSecondary = DarkZapColors.canvas,
    secondaryContainer = DarkZapColors.surface3,
    onSecondaryContainer = DarkZapColors.text,
    tertiary = DarkZapColors.warning,
    onTertiary = DarkZapColors.canvas,
    background = DarkZapColors.canvas,
    onBackground = DarkZapColors.text,
    surface = DarkZapColors.canvas,
    onSurface = DarkZapColors.text,
    surfaceVariant = DarkZapColors.surface2,
    onSurfaceVariant = DarkZapColors.text2,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = DarkZapColors.canvas,
    surfaceContainerLow = DarkZapColors.surface1,
    surfaceContainer = DarkZapColors.surface2,
    surfaceContainerHigh = DarkZapColors.surface3,
    surfaceContainerHighest = DarkZapColors.surface4,
    surfaceBright = DarkZapColors.surface4,
    surfaceDim = DarkZapColors.canvas,
    inverseSurface = ZapPaper,
    inverseOnSurface = ZapInk,
    outline = DarkZapColors.lineStrong,
    outlineVariant = DarkZapColors.line,
    error = DarkZapColors.danger,
    onError = DarkZapColors.canvas,
    errorContainer = DarkZapColors.dangerFill,
    onErrorContainer = DarkZapColors.onDangerFill,
    scrim = DarkZapColors.scrim,
)

private val LightZapColorScheme = lightColorScheme(
    primary = LightZapColors.action,
    onPrimary = LightZapColors.onAction,
    primaryContainer = LightZapColors.actionContainer,
    onPrimaryContainer = LightZapColors.actionText,
    inversePrimary = DarkZapColors.actionText,
    secondary = LightZapColors.verified,
    onSecondary = LightZapColors.onAction,
    secondaryContainer = LightZapColors.surface3,
    onSecondaryContainer = LightZapColors.text,
    tertiary = LightZapColors.warning,
    onTertiary = LightZapColors.onAction,
    background = LightZapColors.canvas,
    onBackground = LightZapColors.text,
    surface = LightZapColors.canvas,
    onSurface = LightZapColors.text,
    surfaceVariant = LightZapColors.surface2,
    onSurfaceVariant = LightZapColors.text2,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = LightZapColors.surface1,
    surfaceContainerLow = LightZapColors.canvas,
    surfaceContainer = LightZapColors.surface2,
    surfaceContainerHigh = LightZapColors.surface3,
    surfaceContainerHighest = LightZapColors.surface4,
    surfaceBright = LightZapColors.surface1,
    surfaceDim = LightZapColors.surface2,
    inverseSurface = ZapCanvas,
    inverseOnSurface = ZapText,
    outline = LightZapColors.lineStrong,
    outlineVariant = LightZapColors.line,
    error = LightZapColors.danger,
    onError = LightZapColors.onAction,
    errorContainer = LightZapColors.dangerFill,
    onErrorContainer = LightZapColors.onDangerFill,
    scrim = LightZapColors.scrim,
)

private val ZapShapes = Shapes(
    extraSmall = RoundedCornerShape(ZapRadius.xs),
    small = RoundedCornerShape(ZapRadius.control),
    medium = RoundedCornerShape(ZapRadius.md),
    large = RoundedCornerShape(ZapRadius.lg),
    extraLarge = RoundedCornerShape(ZapRadius.xl),
)

// Material buttons and SearchBar default to a full pill whatever Shapes says.
// Nothing you press to act is a pill here; pass this explicitly.
val ZapButtonShape = RoundedCornerShape(ZapRadius.control)

@Composable
fun ZapstoreTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkZapColors else LightZapColors
    val colorScheme = if (darkTheme) DarkZapColorScheme else LightZapColorScheme
    CompositionLocalProvider(LocalZapColors provides colors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ZapTypography,
            shapes = ZapShapes,
            content = content,
        )
    }
}
