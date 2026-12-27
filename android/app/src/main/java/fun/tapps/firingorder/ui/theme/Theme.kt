package `fun`.tapps.firingorder.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object FiringColors {
    val Background = Color(0xFF0E1116)
    val Surface = Color(0xFF171C24)
    val SurfaceElevated = Color(0xFF1F2631)
    val Outline = Color(0xFF283140)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
    val Green = Color(0xFF22C55E)
    val GreenDim = Color(0xFF14532D)
    val Amber = Color(0xFFF59E0B)
    val AmberDim = Color(0xFF78350F)
    val Red = Color(0xFFEF4444)
    val RedDim = Color(0xFF7F1D1D)
    val Cyan = Color(0xFF38BDF8)
    val CyanDim = Color(0xFF0C4A6E)
    val Accent = Color(0xFF3B82F6)
}

private val DarkPalette = darkColorScheme(
    primary = FiringColors.Cyan,
    onPrimary = FiringColors.Background,
    secondary = FiringColors.Green,
    onSecondary = FiringColors.Background,
    tertiary = FiringColors.Amber,
    onTertiary = FiringColors.Background,
    error = FiringColors.Red,
    onError = Color.White,
    background = FiringColors.Background,
    onBackground = FiringColors.TextPrimary,
    surface = FiringColors.Surface,
    onSurface = FiringColors.TextPrimary,
    surfaceVariant = FiringColors.SurfaceElevated,
    onSurfaceVariant = FiringColors.TextSecondary,
    outline = FiringColors.Outline,
)

private val AppTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        fontFeatureSettings = "tnum",
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.4.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        fontFeatureSettings = "tnum",
    ),
)

@Composable
fun FiringOrderTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkPalette,
        typography = AppTypography,
        content = content,
    )
}
