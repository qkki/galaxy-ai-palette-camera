package com.example.composition

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraEnhance
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.CameraAmber
import com.example.ui.theme.CameraBlack
import com.example.ui.theme.CameraGlassBorder
import com.example.ui.theme.CameraSuccess
import com.example.ui.theme.CameraTextPrimary
import com.example.ui.theme.CameraTextSecondary
import kotlin.math.abs

/**
 * Clean 6-DoF AR Target Reticle Overlay (Zero face-blocking wireframes):
 * - Center reticle dot + dynamic floating AR Target Circle + hairline spatial guide line
 * - Snap-to-lock Emerald feedback & depth ring cue
 * - Top semantic scene diagnosis pill + director pose/expression prompt
 * - Zero compose / zero overhead when OFF
 */
@Composable
fun CompositionOverlay(
  state: CompositionUiState,
  uiRotationDegrees: Float = 0f,
  onResetSubjectLock: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  if (!state.isEnabled) return
  val ar = state.arTarget
  val tilt = state.tilt
  val directive = state.semanticDirective

  val animOx by animateFloatAsState(ar.offsetX, spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f), label = "arX")
  val animOy by animateFloatAsState(ar.offsetY, spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f), label = "arY")
  val animUiRot by animateFloatAsState(uiRotationDegrees, spring(stiffness = Spring.StiffnessMediumLow), label = "uiRot")
  val reticleColor by animateColorAsState(if (ar.isLocked) CameraSuccess else CameraAmber, label = "arCol")

  Box(modifier = modifier.fillMaxSize().testTag("composition_overlay")) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      val center = Offset(size.width * 0.5f, size.height * 0.5f)
      // 1:1 camera angular mapping ensures target circle stays world-locked on physical spot during panning
      val target = if (ar.isLocked) center else Offset(
        (center.x + animOx * size.width).coerceIn(28.dp.toPx(), size.width - 28.dp.toPx()),
        (center.y + animOy * size.height).coerceIn(48.dp.toPx(), size.height - 48.dp.toPx()),
      )

      // Subtle rule-of-thirds corner dots (minimalist, zero visual noise)
      listOf(0.333f to 0.333f, 0.667f to 0.333f, 0.333f to 0.667f, 0.667f to 0.667f).forEach { (px, py) ->
        drawCircle(Color.White.copy(alpha = 0.28f), 2.dp.toPx(), Offset(px * size.width, py * size.height))
      }

      if (!state.isLensTransitioning) {
        // Hairline spatial tether connecting screen center dot to 6-DoF AR Target Circle
        if (!ar.isLocked) {
          drawLine(
            color = reticleColor.copy(alpha = 0.72f),
            start = center,
            end = target,
            strokeWidth = 1.25.dp.toPx(),
            cap = StrokeCap.Round,
          )
        }

        // Dynamic 6-DoF AR Target Circle + buffered Best-Take countdown ring
        val ringRadius = if (ar.isLocked) 21.dp.toPx() else 23.dp.toPx()
        if (ar.isLocked) {
          drawCircle(CameraSuccess.copy(alpha = 0.22f), ringRadius + 7.dp.toPx(), target)
        }
        drawCircle(reticleColor, ringRadius, target, style = Stroke(width = if (ar.isLocked) 2.5.dp.toPx() else 1.8.dp.toPx()))

        if (state.bestTakeProgress > 0.02f && ar.isLocked) {
          val progRadius = ringRadius + 5.dp.toPx()
          drawArc(
            color = CameraSuccess,
            startAngle = -90f,
            sweepAngle = 360f * state.bestTakeProgress,
            useCenter = false,
            topLeft = Offset(target.x - progRadius, target.y - progRadius),
            size = Size(progRadius * 2f, progRadius * 2f),
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
          )
        } else if (abs(ar.depthRingDelta) > 0.1f && !ar.isLocked) {
          drawArc(
            color = Color.White.copy(alpha = 0.75f),
            startAngle = -60f,
            sweepAngle = 120f,
            useCenter = false,
            topLeft = Offset(target.x - ringRadius - 5.dp.toPx(), target.y - ringRadius - 5.dp.toPx()),
            size = Size((ringRadius + 5.dp.toPx()) * 2f, (ringRadius + 5.dp.toPx()) * 2f),
            style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round),
          )
        }
      }

      // Screen center aiming dot + micro horizon ticks aligned with held orientation
      val centerDotColor = if (ar.isLocked && !state.isLensTransitioning) CameraSuccess else Color.White
      drawCircle(centerDotColor, if (ar.isLocked && !state.isLensTransitioning) 5.dp.toPx() else 4.dp.toPx(), center)
      drawHorizonTicks(center, tilt.rollDegrees - uiRotationDegrees, if (tilt.isLeveled) CameraSuccess else Color.White.copy(alpha = 0.7f))
    }

    // Dock AI Diagnosis + Hint + Director Cue along the physically held top edge & rotate smoothly to horizontal when landscape!
    val snapQuarter = ((uiRotationDegrees.toInt() % 360) + 360) % 360
    val bannerAlign = when (snapQuarter) {
      90 -> Alignment.CenterEnd
      270 -> Alignment.CenterStart
      180 -> Alignment.BottomCenter
      else -> Alignment.TopCenter
    }

    Column(
      modifier = Modifier
        .align(bannerAlign)
        .padding(12.dp)
        .rotateWithLayout(snapQuarter, animUiRot),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      val hintRes = state.hint.messageRes
      Row(
        modifier = Modifier.clip(CircleShape).background(Color(0xB8101216))
          .border(0.75.dp, if (ar.isLocked) CameraSuccess.copy(alpha = 0.8f) else CameraGlassBorder, CircleShape)
          .clickable { onResetSubjectLock() }
          .padding(horizontal = 12.dp, vertical = 6.dp).testTag("composition_hint_pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Icon(
          if (ar.isLocked) Icons.Rounded.CheckCircle else Icons.Rounded.AutoAwesome,
          null,
          tint = if (ar.isLocked) CameraSuccess else CameraAmber,
          modifier = Modifier.size(14.dp),
        )
        val lockText = when {
          state.isLensTransitioning -> stringResource(R.string.comp_status_lens_switching)
          state.isSubjectLocked && state.primarySubject != null ->
            stringResource(R.string.comp_status_locked_fmt, stringResource(state.primarySubject.scene.labelRes))
          state.isAcquiringScene -> stringResource(R.string.comp_status_acquiring)
          else -> stringResource(directive.diagnosis.labelRes)
        }
        Text(
          lockText,
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.SemiBold,
          color = if (state.isSubjectLocked && !state.isLensTransitioning) CameraSuccess else CameraAmber,
        )
        if (directive.diagnosis != SemanticDiagnosis.CLEAR) {
          Text("·", style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary.copy(alpha = 0.5f))
          Text(
            stringResource(directive.diagnosis.labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = CameraAmber,
          )
        }
        if (directive.usedOnDeviceVlm) {
          Text(stringResource(R.string.sem_vlm_tag), style = MaterialTheme.typography.labelSmall, color = Color(0xFF38BDF8))
        }
        if (hintRes != null) {
          Text("·", style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary.copy(alpha = 0.5f))
          Text(
            stringResource(hintRes),
            style = MaterialTheme.typography.labelSmall,
            color = if (ar.isLocked) CameraSuccess else CameraTextPrimary,
          )
        }
        val scoreColor = when {
          state.aestheticScore >= 85 -> CameraSuccess
          state.aestheticScore >= 72 -> CameraAmber
          else -> CameraTextSecondary
        }
        Text("·", style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary.copy(alpha = 0.4f))
        Text(
          stringResource(R.string.comp_score_format, state.aestheticScore),
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.Bold,
          color = scoreColor,
          modifier = Modifier.testTag("live_aesthetic_score"),
        )
      }

      val cueRes = directive.directorCue.messageRes
      AnimatedVisibility(visible = cueRes != null, enter = fadeIn(), exit = fadeOut()) {
        cueRes?.let { res ->
          Row(
            modifier = Modifier.clip(CircleShape).background(Color(0xCC12141A))
              .border(0.75.dp, if (state.isBestTakeReady) CameraSuccess else CameraAmber.copy(alpha = 0.65f), CircleShape)
              .padding(horizontal = 12.dp, vertical = 5.dp)
              .testTag("director_cue_banner"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
          ) {
            Icon(Icons.Rounded.RecordVoiceOver, null, tint = if (state.isBestTakeReady) CameraSuccess else CameraAmber, modifier = Modifier.size(13.dp))
            Text(
              stringResource(res),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Medium,
              color = if (state.isBestTakeReady) CameraSuccess else CameraTextPrimary,
            )
          }
        }
      }
    }
  }
}

private fun Modifier.rotateWithLayout(snapQuarter: Int, animatedDegrees: Float): Modifier =
  this.layout { measurable, constraints ->
    val swapAxes = snapQuarter == 90 || snapQuarter == 270
    val childConstraints = if (swapAxes) {
      constraints.copy(
        minWidth = constraints.minHeight,
        maxWidth = constraints.maxHeight,
        minHeight = constraints.minWidth,
        maxHeight = constraints.maxWidth,
      )
    } else constraints
    val placeable = measurable.measure(childConstraints)
    val layoutW = if (swapAxes) placeable.height else placeable.width
    val layoutH = if (swapAxes) placeable.width else placeable.height
    layout(layoutW, layoutH) {
      placeable.placeWithLayer(
        x = (layoutW - placeable.width) / 2,
        y = (layoutH - placeable.height) / 2,
      ) {
        rotationZ = animatedDegrees
      }
    }
  }

/**
 * Compact AI Composition HUD Strip above the bottom lens bar:
 * - Multi-scheme plans (Smart / Thirds / Half-Body / Env Wide / Center)
 * - Auto-Lens switching toggle (3x/1x)
 * - Best Take auto-capture toggle
 * - Voice prompt mute/unmute toggle (text-only mode when muted)
 */
@Composable
fun CompositionControlStrip(
  state: CompositionUiState,
  onSelectScheme: (CompositionScheme) -> Unit,
  onToggleAutoLens: () -> Unit,
  onToggleBestTake: () -> Unit,
  onToggleVoice: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (!state.isEnabled) return
  val haptic = LocalHapticFeedback.current

  Column(
    modifier = modifier.widthIn(max = 600.dp).padding(horizontal = 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    Row(
      modifier = Modifier.clip(CircleShape).background(Color(0xAD101216))
        .border(0.6.dp, CameraGlassBorder, CircleShape)
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      SchemeChip(CompositionScheme.AUTO_SMART, state.selectedScheme == CompositionScheme.AUTO_SMART, false) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelectScheme(CompositionScheme.AUTO_SMART)
      }
      state.availablePlans.forEach { plan ->
        SchemeChip(plan.scheme, state.selectedScheme == plan.scheme, plan.isRecommended) {
          haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelectScheme(plan.scheme)
        }
      }
    }

    Row(
      modifier = Modifier.clip(CircleShape).background(Color(0xAD101216))
        .border(0.6.dp, CameraGlassBorder, CircleShape)
        .padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      HudFeatureChip(
        icon = Icons.Rounded.CenterFocusStrong,
        label = stringResource(R.string.ar_auto_lens),
        active = state.autoLensEnabled,
        testTag = "auto_lens_toggle_button",
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onToggleAutoLens() },
      )
      HudFeatureChip(
        icon = Icons.Rounded.CameraEnhance,
        label = stringResource(R.string.ar_best_take),
        active = state.autoBestTakeEnabled,
        testTag = "best_take_toggle_button",
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onToggleBestTake() },
      )
      HudFeatureChip(
        icon = if (state.isVoiceEnabled) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
        label = stringResource(R.string.ar_voice_chip),
        active = state.isVoiceEnabled,
        testTag = "voice_coach_toggle_button",
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onToggleVoice() },
      )
    }
  }
}

@Composable
private fun HudFeatureChip(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  active: Boolean,
  testTag: String,
  onClick: () -> Unit,
) {
  Row(
    modifier = Modifier.clip(CircleShape)
      .background(if (active) CameraAmber.copy(alpha = 0.22f) else Color.Transparent)
      .border(0.6.dp, if (active) CameraAmber else CameraGlassBorder, CircleShape)
      .clickable(onClick = onClick)
      .padding(horizontal = 9.dp, vertical = 4.dp)
      .testTag(testTag),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Icon(icon, null, tint = if (active) CameraAmber else CameraTextSecondary, modifier = Modifier.size(13.dp))
    Text(label, style = MaterialTheme.typography.labelSmall, color = if (active) CameraAmber else CameraTextSecondary)
  }
}

@Composable
private fun SchemeChip(
  scheme: CompositionScheme,
  selected: Boolean,
  isRecommended: Boolean,
  onClick: () -> Unit,
) {
  Row(
    modifier = Modifier.clip(CircleShape)
      .background(if (selected) CameraAmber else Color.Transparent)
      .clickable(onClick = onClick)
      .padding(horizontal = 8.dp, vertical = 4.dp)
      .testTag("scheme_chip_${scheme.name}"),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    PlanWireframeIcon(scheme = scheme, tint = if (selected) CameraBlack else CameraTextPrimary, modifier = Modifier.size(13.dp, 11.dp))
    Text(
      stringResource(scheme.labelRes),
      style = MaterialTheme.typography.labelSmall,
      fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
      color = if (selected) CameraBlack else CameraTextPrimary,
    )
    if (isRecommended && !selected) {
      Box(Modifier.size(4.dp).clip(CircleShape).background(CameraAmber))
    }
  }
}

private val DASH = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))

@Composable
private fun PlanWireframeIcon(scheme: CompositionScheme, tint: Color, modifier: Modifier = Modifier) {
  Canvas(modifier = modifier) {
    val w = size.width; val h = size.height
    drawRoundRect(tint.copy(alpha = 0.45f), Offset.Zero, Size(w, h), CornerRadius(3.dp.toPx()), style = Stroke(1.dp.toPx()))
    when (scheme) {
      CompositionScheme.RULE_OF_THIRDS -> {
        drawLine(tint.copy(alpha = 0.35f), Offset(w / 3f, 0f), Offset(w / 3f, h), 0.8.dp.toPx())
        drawCircle(tint, 2.dp.toPx(), Offset(w / 3f, h * 0.36f))
      }
      CompositionScheme.HALF_PORTRAIT -> drawRoundRect(tint, Offset(w * 0.28f, h * 0.28f), Size(w * 0.44f, h * 0.56f), CornerRadius(2.dp.toPx()), style = Stroke(1.1.dp.toPx()))
      CompositionScheme.ENV_WIDE -> drawLine(tint, Offset(0f, h * 0.72f), Offset(w, h * 0.72f), 0.8.dp.toPx(), pathEffect = DASH)
      CompositionScheme.CENTER_SYMMETRY -> drawCircle(tint, 2.2.dp.toPx(), Offset(w * 0.5f, h * 0.5f))
      CompositionScheme.AUTO_SMART -> drawCircle(tint, 2.5.dp.toPx(), Offset(w * 0.5f, h * 0.5f), style = Stroke(1.dp.toPx()))
    }
  }
}

private fun DrawScope.drawHorizonTicks(center: Offset, roll: Float, color: Color) {
  val span = 30.dp.toPx(); val gap = 14.dp.toPx()
  rotate(degrees = -roll, pivot = center) {
    drawLine(color, Offset(center.x - span, center.y), Offset(center.x - gap, center.y), 1.4.dp.toPx(), StrokeCap.Round)
    drawLine(color, Offset(center.x + gap, center.y), Offset(center.x + span, center.y), 1.4.dp.toPx(), StrokeCap.Round)
  }
}
