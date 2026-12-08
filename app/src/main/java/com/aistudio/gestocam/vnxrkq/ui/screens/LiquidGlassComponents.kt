package com.aistudio.gestocam.vnxrkq.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal enum class GestoScreenTab(
  val label: String,
  val sheetTitle: String,
  val sheetSubtitle: String,
  val testTag: String,
) {
  CAMERA("Cámara", "Cámara", "Visor en vivo", "nav_tab_camera"),
  CONTROLS("Controles", "Controles", "Modos y funcionamiento", "nav_tab_controls"),
  GUIDE("Guía", "Guía", "Gestos, puntero y modos", "nav_tab_guide"),
  AUTH("Autorización", "Autorización", "Permisos del sistema", "nav_tab_auth"),
}

@Composable
internal fun LiquidGlassCard(
  modifier: Modifier = Modifier,
  borderAccentColor: Color? = null,
  content: @Composable () -> Unit,
) {
  val shape = RoundedCornerShape(22.dp)
  val borderBrush =
    if (borderAccentColor != null) {
      Brush.verticalGradient(
        colors = listOf(borderAccentColor.copy(alpha = 0.52f), borderAccentColor.copy(alpha = 0.22f))
      )
    } else {
      Brush.verticalGradient(
        colors = listOf(Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.06f))
      )
    }
  val fillBrush =
    Brush.verticalGradient(
      colors = listOf(Color.White.copy(alpha = 0.068f), Color.White.copy(alpha = 0.028f))
    )

  Box(
    modifier =
      modifier
        .clip(shape)
        .background(fillBrush, shape)
        .border(BorderStroke(1.dp, borderBrush), shape)
  ) {
    content()
  }
}

@Composable
internal fun LiquidPearlButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
  content: @Composable () -> Unit,
) {
  val fillBrush = Brush.verticalGradient(colors = listOf(Color.White, Color(0xFFEAE7E0)))
  Button(
    onClick = onClick,
    enabled = enabled,
    shape = CircleShape,
    contentPadding = PaddingValues(0.dp),
    colors =
      ButtonDefaults.buttonColors(
        containerColor = Color.Transparent,
        contentColor = Color(0xFF09090B),
        disabledContainerColor = Color.White.copy(alpha = 0.45f),
        disabledContentColor = Color(0xFF09090B).copy(alpha = 0.65f),
      ),
    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
    modifier =
      modifier
        .clip(CircleShape)
        .background(fillBrush, CircleShape)
        .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.8f)), CircleShape),
  ) {
    Row(
      modifier = Modifier.padding(contentPadding),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.Center,
    ) {
      content()
    }
  }
}

@Composable
internal fun LiquidGlassPillButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  tintColor: Color? = null,
  contentColor: Color = Color(0xFFF5F5F7),
  contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
  content: @Composable () -> Unit,
) {
  val topFill = tintColor?.copy(alpha = 0.24f) ?: Color.White.copy(alpha = 0.14f)
  val bottomFill = tintColor?.copy(alpha = 0.10f) ?: Color.White.copy(alpha = 0.055f)
  val topBorder = tintColor?.copy(alpha = 0.46f) ?: Color.White.copy(alpha = 0.26f)
  val bottomBorder = tintColor?.copy(alpha = 0.22f) ?: Color.White.copy(alpha = 0.08f)

  Button(
    onClick = onClick,
    enabled = enabled,
    shape = CircleShape,
    contentPadding = PaddingValues(0.dp),
    colors =
      ButtonDefaults.buttonColors(
        containerColor = Color.Transparent,
        contentColor = contentColor,
        disabledContainerColor = Color.Transparent,
        disabledContentColor = contentColor.copy(alpha = 0.5f),
      ),
    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
    modifier =
      modifier
        .clip(CircleShape)
        .background(Brush.verticalGradient(listOf(topFill, bottomFill)), CircleShape)
        .border(
          BorderStroke(1.dp, Brush.verticalGradient(listOf(topBorder, bottomBorder))),
          CircleShape,
        ),
  ) {
    Row(
      modifier = Modifier.padding(contentPadding),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.Center,
    ) {
      content()
    }
  }
}

@Composable
internal fun StatusBadgePill(label: String, color: Color) {
  Box(
    modifier =
      Modifier.clip(CircleShape)
        .background(color.copy(alpha = 0.15f))
        .border(1.dp, color.copy(alpha = 0.35f), CircleShape)
        .padding(horizontal = 12.dp, vertical = 6.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelMedium,
      color = color,
      maxLines = 1,
    )
  }
}
