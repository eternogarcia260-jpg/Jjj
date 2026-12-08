package com.aistudio.gestocam.vnxrkq.ui.screens.sheets

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aistudio.gestocam.vnxrkq.ui.screens.GestoScreenTab
import com.aistudio.gestocam.vnxrkq.ui.theme.LocalGestoColors

@Composable
internal fun FloatingLiquidGlassDock(
  activeTab: GestoScreenTab,
  isDetectorActive: Boolean,
  isWandActive: Boolean,
  isVoiceListening: Boolean = false,
  needsSetup: Boolean,
  onSelectTab: (GestoScreenTab) -> Unit,
) {
  val tabs = GestoScreenTab.entries
  val gestoColors = LocalGestoColors.current
  val density = LocalDensity.current
  val tabBounds = remember { mutableStateMapOf<GestoScreenTab, Pair<Dp, Dp>>() }
  val activeBounds = tabBounds[activeTab]

  Box(
    contentAlignment = Alignment.Center,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
  ) {
    BoxWithConstraints(
      modifier =
        Modifier.widthIn(max = 430.dp)
          .fillMaxWidth()
          .clip(CircleShape)
          .background(
            Brush.verticalGradient(
              listOf(
                Color(0xFF1C1C1E).copy(alpha = 0.88f),
                Color(0xFF0C0C0E).copy(alpha = 0.94f),
              )
            ),
            CircleShape,
          )
          .border(
            BorderStroke(
              1.dp,
              Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.08f))
              ),
            ),
            CircleShape,
          )
          .padding(4.dp)
          .testTag("floating_screen_dock")
    ) {
      val compactLabels = maxWidth < 380.dp || density.fontScale > 1.05f
      val ultraCompact = maxWidth < 330.dp
      val dockMaxWidth = maxWidth
      val pillOffset by
        animateDpAsState(
          targetValue = activeBounds?.first ?: 0.dp,
          animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMedium),
          label = "dockPillOffset",
        )
      val pillWidth by
        animateDpAsState(
          targetValue = activeBounds?.second ?: 0.dp,
          animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMedium),
          label = "dockPillWidth",
        )

      Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Box(modifier = Modifier.widthIn(min = dockMaxWidth)) {
          if (pillWidth > 0.dp) {
            Box(
              modifier =
                Modifier.align(Alignment.CenterStart)
                  .offset(x = pillOffset)
                  .width(pillWidth)
                  .height(40.dp)
                  .clip(CircleShape)
                  .background(
                    Brush.verticalGradient(listOf(Color.White, Color(0xFFEAE7E0))),
                    CircleShape,
                  )
                  .border(1.dp, Color.White.copy(alpha = 0.9f), CircleShape)
            )
          }

          Row(
            modifier = Modifier.widthIn(min = dockMaxWidth),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            tabs.forEach { tab ->
              val isSelected = tab == activeTab
              val icon: ImageVector =
                when (tab) {
                  GestoScreenTab.CAMERA -> Icons.Rounded.Videocam
                  GestoScreenTab.CONTROLS -> Icons.Rounded.Tune
                  GestoScreenTab.GUIDE -> Icons.Rounded.MenuBook
                  GestoScreenTab.AUTH -> Icons.Rounded.VerifiedUser
                }
              val dotColor: Color? =
                when {
                  tab == GestoScreenTab.CAMERA && isDetectorActive && !isSelected ->
                    gestoColors.signalGreen
                  tab == GestoScreenTab.CONTROLS &&
                    isDetectorActive &&
                    (isWandActive || isVoiceListening) &&
                    !isSelected ->
                    gestoColors.signalGreen
                  tab == GestoScreenTab.AUTH && needsSetup && !isSelected -> gestoColors.amberPulse
                  else -> null
                }

              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier =
                  Modifier.heightIn(min = 48.dp)
                    .onGloballyPositioned { coords ->
                      val xDp = with(density) { coords.positionInParent().x.toDp() }
                      val wDp = with(density) { coords.size.width.toDp() }
                      if (wDp > 0.dp) {
                        tabBounds[tab] = xDp to wDp
                      }
                    }
                    .clip(CircleShape)
                    .semantics(mergeDescendants = true) {
                      role = Role.Tab
                      selected = isSelected
                      contentDescription = tab.label
                    }
                    .clickable(
                      interactionSource = remember { MutableInteractionSource() },
                      indication = null,
                      onClick = { onSelectTab(tab) },
                    )
                    .padding(
                      horizontal =
                        when {
                          ultraCompact -> 5.dp
                          compactLabels -> 7.dp
                          else -> 10.dp
                        }
                    )
                    .testTag(tab.testTag),
              ) {
                Icon(
                  imageVector = icon,
                  contentDescription = null,
                  tint = if (isSelected) Color(0xFF09090B) else Color(0xFFD6D3CB),
                  modifier =
                    Modifier.size(
                      when {
                        ultraCompact -> 13.dp
                        compactLabels -> 14.dp
                        else -> 16.dp
                      }
                    ),
                )
                Spacer(modifier = Modifier.width(if (ultraCompact) 2.dp else if (compactLabels) 3.dp else 5.dp))
                Text(
                  text = tab.label,
                  style =
                    MaterialTheme.typography.labelMedium.copy(
                      fontSize =
                        when {
                          ultraCompact -> 10.5.sp
                          compactLabels -> 11.sp
                          else -> 12.sp
                        }
                    ),
                  fontWeight = FontWeight.SemiBold,
                  color = if (isSelected) Color(0xFF09090B) else Color(0xFFE8E6E0),
                  maxLines = 1,
                  softWrap = false,
                )
                if (dotColor != null) {
                  Spacer(modifier = Modifier.width(if (ultraCompact) 3.dp else 4.dp))
                  Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                }
              }
            }
          }
        }
      }
    }
  }
}
