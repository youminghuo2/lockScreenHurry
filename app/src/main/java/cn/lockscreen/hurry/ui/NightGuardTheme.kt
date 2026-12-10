package cn.lockscreen.hurry.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val MorningBlue = lightColorScheme(
    primary = Color(0xFF305BB2),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE8FF),
    onPrimaryContainer = Color(0xFF173B79),
    secondary = Color(0xFF45658D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE7EEFA),
    onSecondaryContainer = Color(0xFF284566),
    tertiary = Color(0xFF5163BD),
    onTertiary = Color.White,
    background = Color(0xFFF3F6FA),
    onBackground = Color(0xFF1C2B43),
    surface = Color(0xFFF3F6FA),
    onSurface = Color(0xFF1C2B43),
    surfaceVariant = Color(0xFFE7EEFA),
    onSurfaceVariant = Color(0xFF53647C),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF0F3F8),
    surfaceContainer = Color(0xFFEBF0F7),
    surfaceContainerHigh = Color(0xFFE3ECFC),
    surfaceContainerHighest = Color(0xFFDAE5F7),
    outline = Color(0xFF7587A2),
    outlineVariant = Color(0xFFDCE3ED),
    error = Color(0xFFAE3648),
    onError = Color.White,
    errorContainer = Color(0xFFFFDCE0),
    onErrorContainer = Color(0xFF742233),
)

private val MidnightBlue = darkColorScheme(
    primary = Color(0xFFB6D1FF),
    onPrimary = Color(0xFF102C50),
    primaryContainer = Color(0xFF2A3C55),
    onPrimaryContainer = Color(0xFFD5E5FF),
    secondary = Color(0xFFB1C8EA),
    onSecondary = Color(0xFF203C5F),
    secondaryContainer = Color(0xFF2A3C55),
    onSecondaryContainer = Color(0xFFD9E8FF),
    tertiary = Color(0xFFC6BEFF),
    onTertiary = Color(0xFF322970),
    background = Color(0xFF10151E),
    onBackground = Color(0xFFEEF3FC),
    surface = Color(0xFF10151E),
    onSurface = Color(0xFFEEF3FC),
    surfaceVariant = Color(0xFF273548),
    onSurfaceVariant = Color(0xFFBCC9DA),
    surfaceContainerLowest = Color(0xFF18212E),
    surfaceContainerLow = Color(0xFF202B3B),
    surfaceContainer = Color(0xFF283343),
    surfaceContainerHigh = Color(0xFF273548),
    surfaceContainerHighest = Color(0xFF324257),
    outline = Color(0xFF849AB9),
    outlineVariant = Color(0xFF314766),
    error = Color(0xFFFFB5C1),
    onError = Color(0xFF6A1C30),
    errorContainer = Color(0xFF512B3C),
    onErrorContainer = Color(0xFFFFDAE1),
)

private val GuardTypography = Typography(
    displaySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 40.sp, lineHeight = 49.sp, letterSpacing = (-1.2).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 32.sp, lineHeight = 41.sp, letterSpacing = (-0.7).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 25.sp, lineHeight = 34.sp, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 21.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 24.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 25.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 23.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp),
)

/** 提供蓝色浅深主题，并仅过渡颜色，保留页面与 PIN 输入的同一状态实例。 */
@Composable
fun NightGuardTheme(dark: Boolean, content: @Composable () -> Unit) {
    val target = if (dark) MidnightBlue else MorningBlue
    val colors = target.copy(
        primary = blendThemeColor(target.primary, "primary"),
        onPrimary = blendThemeColor(target.onPrimary, "onPrimary"),
        primaryContainer = blendThemeColor(target.primaryContainer, "primaryContainer"),
        onPrimaryContainer = blendThemeColor(target.onPrimaryContainer, "onPrimaryContainer"),
        secondaryContainer = blendThemeColor(target.secondaryContainer, "secondaryContainer"),
        onSecondaryContainer = blendThemeColor(target.onSecondaryContainer, "onSecondaryContainer"),
        background = blendThemeColor(target.background, "background"),
        onBackground = blendThemeColor(target.onBackground, "onBackground"),
        surface = blendThemeColor(target.surface, "surface"),
        onSurface = blendThemeColor(target.onSurface, "onSurface"),
        onSurfaceVariant = blendThemeColor(target.onSurfaceVariant, "onSurfaceVariant"),
        surfaceContainerLowest = blendThemeColor(target.surfaceContainerLowest, "surfaceLowest"),
        surfaceContainerLow = blendThemeColor(target.surfaceContainerLow, "surfaceLow"),
        surfaceContainer = blendThemeColor(target.surfaceContainer, "surfaceContainer"),
        surfaceContainerHigh = blendThemeColor(target.surfaceContainerHigh, "surfaceHigh"),
        surfaceContainerHighest = blendThemeColor(target.surfaceContainerHighest, "surfaceHighest"),
        outlineVariant = blendThemeColor(target.outlineVariant, "outlineVariant"),
        error = blendThemeColor(target.error, "error"),
        errorContainer = blendThemeColor(target.errorContainer, "errorContainer"),
        onErrorContainer = blendThemeColor(target.onErrorContainer, "onErrorContainer"),
    )
    MaterialTheme(
        colorScheme = colors,
        typography = GuardTypography,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(12.dp),
            small = RoundedCornerShape(18.dp),
            medium = RoundedCornerShape(24.dp),
            large = RoundedCornerShape(30.dp),
            extraLarge = RoundedCornerShape(36.dp),
        ),
        content = content,
    )
}

@Composable
private fun blendThemeColor(target: Color, label: String): Color {
    val color by animateColorAsState(targetValue = target, animationSpec = tween(360), label = label)
    return color
}
