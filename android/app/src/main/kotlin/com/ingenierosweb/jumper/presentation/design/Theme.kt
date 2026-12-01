package com.ingenierosweb.jumper.presentation.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Space { const val Screen = 24; const val Gap = 16; const val Small = 8 }
private val Day = lightColorScheme(primary = Color(0xFF155D62), onPrimary = Color(0xFFF2F8F6),
    background = Color(0xFFF2F3F0), onBackground = Color(0xFF19292C), surface = Color(0xFFF9FAF7),
    onSurface = Color(0xFF19292C), surfaceVariant = Color(0xFFE4E9E5), onSurfaceVariant = Color(0xFF4D6263),
    outline = Color(0xFF6F8281), secondary = Color(0xFF94632D), secondaryContainer = Color(0xFFD8E7E2),
    onSecondaryContainer = Color(0xFF155D62), error = Color(0xFFAE353D))
private val Night = darkColorScheme(primary = Color(0xFF8CD2CC), onPrimary = Color(0xFF0E3539),
    background = Color(0xFF111A1C), onBackground = Color(0xFFE5EEEA), surface = Color(0xFF192528),
    onSurface = Color(0xFFE5EEEA), surfaceVariant = Color(0xFF26383B), onSurfaceVariant = Color(0xFFACC1BE),
    outline = Color(0xFF829B97), secondary = Color(0xFFE2B57D), secondaryContainer = Color(0xFF25484A),
    onSecondaryContainer = Color(0xFFA9E2D8), error = Color(0xFFFFB1B4))
@Composable fun JumperTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Night else Day,
        typography = Typography(
            displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 88.sp, fontWeight = FontWeight.Light, letterSpacing = (-4).sp),
            headlineLarge = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Medium, letterSpacing = (-1).sp),
            headlineMedium = TextStyle(fontSize = 25.sp, fontWeight = FontWeight.Medium),
            titleLarge = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Medium),
            bodyLarge = TextStyle(fontSize = 16.sp), bodyMedium = TextStyle(fontSize = 14.sp),
            labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium)
        ), content = content)
}
