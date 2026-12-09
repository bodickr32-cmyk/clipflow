package com.clipflow.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object C {
    val Bg = Color(0xFF0F1115)
    val Surface = Color(0xFF181B22)
    val Surface2 = Color(0xFF22262F)
    val Line = Color(0xFF2A2E38)
    val Text = Color(0xFFF2F3F5)
    val Muted = Color(0xFF9BA1AD)
    val Faint = Color(0xFF7D8390)
    val Lime = Color(0xFFC6F432)
    val LimeSoft = Color(0xFF1C2A12)
    val Violet = Color(0xFF8B7CFF)
    val VioletSoft = Color(0xFF221F3A)
    val VioletText = Color(0xFFB7ADFF)
    val Red = Color(0xFFFF8A80)
    val RedSoft = Color(0xFF3A1A1A)
}

private val scheme = darkColorScheme(
    primary = C.Lime, onPrimary = C.Bg,
    secondary = C.Violet, onSecondary = C.Bg,
    background = C.Bg, onBackground = C.Text,
    surface = C.Bg, onSurface = C.Text,
    surfaceVariant = C.Surface, onSurfaceVariant = C.Muted,
    surfaceContainer = C.Surface, surfaceContainerHigh = C.Surface2,
    outline = C.Line, error = C.Red,
)

private val typography = Typography(
    headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 13.sp, color = C.Muted),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
)

@Composable
fun ClipflowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme,
        typography = typography,
        shapes = Shapes(
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(18.dp),
            large = RoundedCornerShape(24.dp),
        ),
    ) {
        // No Scaffold/Surface at the root, so set the default text color here (else titles render black).
        CompositionLocalProvider(LocalContentColor provides C.Text, content = content)
    }
}
