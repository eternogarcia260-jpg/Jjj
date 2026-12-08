package com.aistudio.gestocam.vnxrkq.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

data class GestoSemanticColors(
  val signalGreen: Color,
  val signalGreenContainer: Color,
  val amberPulse: Color,
  val amberPulseContainer: Color,
  val hudBorder: Color,
  val monoTelemetry: Color,
  val specularHighlight: Color = GlassRimHighlight,
  val glassContainer: Color = GlassContainer,
)

val LocalGestoColors =
  staticCompositionLocalOf {
    GestoSemanticColors(
      signalGreen = MintSignal,
      signalGreenContainer = MintSignalContainer,
      amberPulse = AmberLuminous,
      amberPulseContainer = AmberLuminousContainer,
      hudBorder = GlassSpecularBorder,
      monoTelemetry = PearlSoft,
      specularHighlight = GlassRimHighlight,
      glassContainer = GlassContainer,
    )
  }

private val GestoDarkColorScheme =
  darkColorScheme(
    primary = PearlWhite,
    onPrimary = OnPearlDark,
    primaryContainer = GlassContainer,
    onPrimaryContainer = PearlWhite,
    secondary = MintSignal,
    onSecondary = Color(0xFF041A09),
    secondaryContainer = MintSignalContainer,
    onSecondaryContainer = Color(0xFFA6F7B9),
    tertiary = AmberLuminous,
    onTertiary = Color(0xFF221400),
    tertiaryContainer = AmberLuminousContainer,
    onTertiaryContainer = Color(0xFFFFD180),
    background = PureBlackBg,
    onBackground = TextPrimaryDark,
    surface = GlassSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = GlassSurfaceVariant,
    onSurfaceVariant = TextSecondaryDark,
    surfaceContainerHigh = GlassSurfaceHigh,
    outline = GlassSpecularBorder,
    error = CrimsonAlert,
    errorContainer = CrimsonAlertContainer,
    onError = Color.White,
    onErrorContainer = Color(0xFFFFD2CE),
  )

private val GestoLightColorScheme =
  lightColorScheme(
    primary = GraphitePrimaryLight,
    onPrimary = Color.White,
    primaryContainer = GraphiteContainerLight,
    onPrimaryContainer = Color(0xFF111113),
    secondary = MintSecondaryLight,
    onSecondary = Color.White,
    secondaryContainer = MintContainerLight,
    onSecondaryContainer = Color(0xFF05240E),
    tertiary = AmberTertiaryLight,
    onTertiary = Color.White,
    background = CrispLightBg,
    onBackground = TextPrimaryLight,
    surface = CrispLightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = CrispLightSurfaceVariant,
    onSurfaceVariant = TextSecondaryLight,
    outline = Color(0xFFD0CEC6),
    error = Color(0xFFBA1A1A),
    errorContainer = Color(0xFFFFDAD6),
    onError = Color.White,
    onErrorContainer = Color(0xFF410002),
  )

private val GestoShapes =
  Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
  )

@Composable
fun GestoCamTheme(
  darkTheme: Boolean = true,
  content: @Composable () -> Unit,
) {
  val colorScheme = if (darkTheme) GestoDarkColorScheme else GestoLightColorScheme
  val semanticColors =
    if (darkTheme) {
      GestoSemanticColors(
        signalGreen = MintSignal,
        signalGreenContainer = MintSignalContainer,
        amberPulse = AmberLuminous,
        amberPulseContainer = AmberLuminousContainer,
        hudBorder = GlassSpecularBorder,
        monoTelemetry = PearlSoft,
        specularHighlight = GlassRimHighlight,
        glassContainer = GlassContainer,
      )
    } else {
      GestoSemanticColors(
        signalGreen = MintSecondaryLight,
        signalGreenContainer = MintContainerLight,
        amberPulse = AmberTertiaryLight,
        amberPulseContainer = Color(0xFFFFE6A8),
        hudBorder = Color(0xFFD0CEC6),
        monoTelemetry = GraphitePrimaryLight,
        specularHighlight = Color(0x66FFFFFF),
        glassContainer = Color(0x14000000),
      )
    }

  CompositionLocalProvider(LocalGestoColors provides semanticColors) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = Typography,
      shapes = GestoShapes,
      content = content,
    )
  }
}
