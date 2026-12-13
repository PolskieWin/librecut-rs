package org.libre.cut.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Studio Dark color tokens — warm copper accent, crisp slate surfaces, high contrast
val StudioVoid = Color(0xFF0A0A0D)
val StudioSurface = Color(0xFF111218)
val StudioCard = Color(0xFF171922)
val StudioElevated = Color(0xFF1F222E)
val StudioOutline = Color(0xFF2D3140)
val StudioTextPrimary = Color(0xFFF3F4F8)
val StudioTextMuted = Color(0xFF98A0B3)

val CopperPrimary = Color(0xFFFF7A3D)
val CopperContainer = Color(0xFF3E1F10)
val OnCopperContainer = Color(0xFFFFD8C4)
val CyanSecondary = Color(0xFF38BDF8)
val CyanContainer = Color(0xFF0E2C3B)
val MintTertiary = Color(0xFF34D399)
val MintContainer = Color(0xFF0D2E22)
val DangerRed = Color(0xFFF43F5E)

// Distinct track color pills on timeline
val TrackMainColor = Color(0xFF2563EB)
val TrackOverlayColor = Color(0xFF0891B2)
val TrackTextColor = Color(0xFFD97706)
val TrackStickerColor = Color(0xFF9333EA)
val TrackAudioColor = Color(0xFF059669)

private val StudioCopperDarkScheme = darkColorScheme(
    primary = CopperPrimary,
    onPrimary = Color(0xFF1E0B02),
    primaryContainer = CopperContainer,
    onPrimaryContainer = OnCopperContainer,
    secondary = CyanSecondary,
    onSecondary = Color(0xFF021926),
    secondaryContainer = CyanContainer,
    onSecondaryContainer = Color(0xFFBAE6FD),
    tertiary = MintTertiary,
    onTertiary = Color(0xFF022015),
    tertiaryContainer = MintContainer,
    onTertiaryContainer = Color(0xFFA7F3D0),
    background = StudioVoid,
    onBackground = StudioTextPrimary,
    surface = StudioSurface,
    onSurface = StudioTextPrimary,
    surfaceVariant = StudioElevated,
    onSurfaceVariant = StudioTextMuted,
    surfaceContainerLowest = StudioVoid,
    surfaceContainerLow = StudioSurface,
    surfaceContainer = StudioCard,
    surfaceContainerHigh = StudioElevated,
    surfaceContainerHighest = Color(0xFF272B3A),
    outline = StudioOutline,
    outlineVariant = Color(0xFF222532),
    error = DangerRed,
    onError = Color.White,
)

private val StudioShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val StudioTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 10.sp,
        lineHeight = 12.sp,
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Medium,
    ),
)

@Composable
fun LibreCutExpressiveTheme(
    useDynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scheme: ColorScheme = if (useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val dyn = dynamicDarkColorScheme(context)
        dyn.copy(
            background = StudioVoid,
            surface = StudioSurface,
            surfaceContainerLowest = StudioVoid,
            surfaceContainerLow = StudioSurface,
            surfaceContainer = StudioCard,
            surfaceContainerHigh = StudioElevated,
        )
    } else {
        StudioCopperDarkScheme
    }

    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        shapes = StudioShapes,
        typography = StudioTypography,
        content = content,
    )
}
