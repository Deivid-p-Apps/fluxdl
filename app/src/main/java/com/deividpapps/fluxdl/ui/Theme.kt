package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deividpapps.fluxdl.data.AppSettings

/**
 * Tokens dos cartões onde a barra de progresso do torrent mora
 * (surfaceContainerHigh + onSurfaceVariant dos dois temas).
 * Extraídos para o teste de contraste provar os números reais
 * do tema, não cópias: trilho (borda) x cartão e primary x
 * interior do trilho (o próprio cartão) >= 4,5:1 nos 4 accents.
 */
internal val FluxDarkCard = Color(0xFF262626)
internal val FluxDarkOnSurfaceVariant = Color(0xFFBDBDBD)
internal val FluxLightCard = Color(0xFFECECEC)
internal val FluxLightOnSurfaceVariant = Color(0xFF555555)

/** Cor do check sobre a swatch pastel do accent: escura fixa, contraste
 * alto sobre os 4 pastéis nos dois temas (onPrimary no claro é branco e
 * sumia sobre o pastel). */
val AccentSwatchCheckColor = Color(0xFF101410)

/** Cor de destaque por nome salvo nas configurações (única fonte das swatches). */
fun accentColorFor(name: String): Color = when (name) {
    "AZUL" -> Color(0xFF7AA8FF)
    "ROXO" -> Color(0xFFB18CFF)
    "AMBAR" -> Color(0xFFFFC46B)
    else -> Color(0xFF66BB8A) // VERDE
}

/**
 * Primary do tema claro: versão escurecida do accent com contraste >= 4,5:1
 * sobre branco (texto de botão). O accent puro no claro ficava entre
 * ~3,0:1 (âmbar) e ~4,3:1 (verde/azul) — reprovado pra texto.
 */
internal fun lightPrimaryFor(name: String): Color = when (name) {
    "AZUL" -> Color(0xFF1D4ED8)
    "ROXO" -> Color(0xFF6D28D9)
    "AMBAR" -> Color(0xFF92400E)
    else -> Color(0xFF166534) // VERDE
}

/**
 * Papéis secundário/terciário distintos do primary (chips de status
 * Concluído/Pausado não podem ser quase a mesma cor do Baixando):
 * secundário puxa pro azul-acinzentado, terciário pro âmbar (ou verde-azulado
 * quando o accent já é âmbar).
 */
private fun secondaryAccentFor(name: String, accent: Color): Color =
    lerp(accent, Color(0xFF7A8AA6), 0.55f)

private fun tertiaryAccentFor(name: String, accent: Color): Color =
    if (name == "AMBAR") {
        lerp(accent, Color(0xFF2DD4BF), 0.55f)
    } else {
        lerp(accent, Color(0xFFFFB020), 0.55f)
    }

private fun fluxTypography(): Typography = Typography(
    headlineMedium = TextStyle(
        fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold
    ),
    headlineSmall = TextStyle(
        fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold
    ),
    titleLarge = TextStyle(
        fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium
    )
)

/**
 * Esquema de cores real do tema (accent x claro/escuro), fora da
 * composição para o teste de contraste provar os tokens que a UI
 * usa — nada de cópia de fórmula no teste.
 */
internal fun fluxColorScheme(accentName: String, dark: Boolean): ColorScheme {
    val accent = accentColorFor(accentName)
    val secondaryAccent = secondaryAccentFor(accentName, accent)
    val tertiaryAccent = tertiaryAccentFor(accentName, accent)
    return if (dark) {
        val background = Color(0xFF151515)
        val surface = Color(0xFF1E1E1E)
        darkColorScheme(
            primary = accent,
            onPrimary = Color(0xFF101410),
            primaryContainer = lerp(background, accent, 0.38f),
            onPrimaryContainer = lerp(Color.White, accent, 0.30f),
            inversePrimary = lerp(Color.Black, accent, 0.65f),
            secondary = secondaryAccent,
            onSecondary = Color(0xFF101410),
            secondaryContainer = lerp(background, secondaryAccent, 0.38f),
            onSecondaryContainer = lerp(Color.White, secondaryAccent, 0.30f),
            tertiary = tertiaryAccent,
            onTertiary = Color(0xFF101410),
            tertiaryContainer = lerp(background, tertiaryAccent, 0.38f),
            onTertiaryContainer = lerp(Color.White, tertiaryAccent, 0.30f),
            background = background,
            onBackground = Color(0xFFF2F2F2),
            surface = surface,
            onSurface = Color(0xFFF2F2F2),
            surfaceVariant = Color(0xFF2A2A2A),
            onSurfaceVariant = FluxDarkOnSurfaceVariant,
            surfaceTint = accent,
            inverseSurface = Color(0xFFF2F2F2),
            inverseOnSurface = Color(0xFF1E1E1E),
            error = Color(0xFFFF8A80),
            onError = Color(0xFF3A0A06),
            errorContainer = Color(0xFF5F1F1F),
            onErrorContainer = Color(0xFFFFDAD4),
            outline = Color(0xFF4A4A4A),
            outlineVariant = Color(0xFF333333),
            scrim = Color.Black,
            surfaceBright = Color(0xFF333333),
            surfaceDim = background,
            surfaceContainerLowest = Color(0xFF101010),
            surfaceContainerLow = Color(0xFF1A1A1A),
            surfaceContainer = surface,
            surfaceContainerHigh = FluxDarkCard,
            surfaceContainerHighest = Color(0xFF2E2E2E)
        )
    } else {
        val background = Color(0xFFF6F6F6)
        lightColorScheme(
            primary = lightPrimaryFor(accentName),
            onPrimary = Color.White,
            primaryContainer = lerp(Color.White, accent, 0.34f),
            onPrimaryContainer = lerp(Color.Black, accent, 0.45f),
            inversePrimary = accent,
            secondary = lerp(Color.Black, secondaryAccent, 0.45f),
            onSecondary = Color.White,
            secondaryContainer = lerp(Color.White, secondaryAccent, 0.34f),
            onSecondaryContainer = lerp(Color.Black, secondaryAccent, 0.45f),
            tertiary = lerp(Color.Black, tertiaryAccent, 0.45f),
            onTertiary = Color.White,
            tertiaryContainer = lerp(Color.White, tertiaryAccent, 0.34f),
            onTertiaryContainer = lerp(Color.Black, tertiaryAccent, 0.45f),
            background = background,
            onBackground = Color(0xFF171717),
            surface = Color.White,
            onSurface = Color(0xFF171717),
            surfaceVariant = Color(0xFFE9E9E9),
            onSurfaceVariant = FluxLightOnSurfaceVariant,
            surfaceTint = accent,
            inverseSurface = Color(0xFF2B2B2B),
            inverseOnSurface = Color(0xFFF2F2F2),
            error = Color(0xFFBA1A1A),
            onError = Color.White,
            errorContainer = Color(0xFFFFDAD4),
            onErrorContainer = Color(0xFF410002),
            outline = Color(0xFF9A9A9A),
            outlineVariant = Color(0xFFD8D8D8),
            scrim = Color.Black,
            surfaceBright = Color.White,
            surfaceDim = Color(0xFFE4E4E4),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFFAFAFA),
            surfaceContainer = Color(0xFFF2F2F2),
            surfaceContainerHigh = FluxLightCard,
            surfaceContainerHighest = Color(0xFFE6E6E6)
        )
    }
}

/**
 * Tema único do app: TODOS os papéis de cor definidos nos dois esquemas,
 * derivados do accent — nenhum roxo baseline do Material vazando em
 * sheets/chips/badges. Escuro por padrão: fundo #151515, cartões grafite.
 */
@Composable
fun FluxTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (settings.themeMode) {
        "LIGHT" -> false
        "DARK" -> true
        else -> systemDark
    }
    val scheme = fluxColorScheme(settings.accent, dark)
    // M3 Expressive adotado só onde não mexe no visual aprovado:
    // motionScheme expressivo (springs) nos componentes que já animam
    // (chips, sheets, FAB) e os raios novos largeIncreased/
    // extraLargeIncreased/extraExtraLarge alinhados à escala atual.
    // Cores, tipografia e raios existentes são os mesmos de antes —
    // nada de paleta expressiva baseline nem forma decorativa nova.
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = fluxTypography(),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(20.dp),
            extraLarge = RoundedCornerShape(28.dp),
            largeIncreased = RoundedCornerShape(24.dp),
            extraLargeIncreased = RoundedCornerShape(32.dp),
            extraExtraLarge = RoundedCornerShape(40.dp)
        ),
        content = content
    )
}
