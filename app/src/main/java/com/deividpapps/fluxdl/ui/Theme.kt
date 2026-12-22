package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.data.AppSettings

private fun accentColor(name: String): Color = when (name) {
    "AZUL" -> Color(0xFF7AA8FF)
    "ROXO" -> Color(0xFFB18CFF)
    "AMBAR" -> Color(0xFFFFC46B)
    else -> Color(0xFF66BB8A) // VERDE
}

/** Escuro por padrão: fundo #151515, cartões grafite #2A2A2A. */
@Composable
fun FluxTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (settings.themeMode) {
        "LIGHT" -> false
        "DARK" -> true
        else -> systemDark
    }
    val accent = accentColor(settings.accent)
    val scheme = if (dark) {
        darkColorScheme(
            primary = accent,
            onPrimary = Color(0xFF101410),
            secondary = accent,
            background = Color(0xFF151515),
            onBackground = Color(0xFFF2F2F2),
            surface = Color(0xFF1E1E1E),
            onSurface = Color(0xFFF2F2F2),
            surfaceVariant = Color(0xFF2A2A2A),
            onSurfaceVariant = Color(0xFFBDBDBD),
            outline = Color(0xFF3A3A3A),
            error = Color(0xFFFF8A80)
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = Color(0xFF101410),
            secondary = accent,
            background = Color(0xFFF6F6F6),
            onBackground = Color(0xFF171717),
            surface = Color.White,
            onSurface = Color(0xFF171717),
            surfaceVariant = Color(0xFFE9E9E9),
            onSurfaceVariant = Color(0xFF555555),
            outline = Color(0xFFCCCCCC),
            error = Color(0xFFBA1A1A)
        )
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(18.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(28.dp)
        ),
        content = content
    )
}
