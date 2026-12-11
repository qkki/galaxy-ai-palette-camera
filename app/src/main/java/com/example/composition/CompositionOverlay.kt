package com.example.composition

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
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
import kotlin.math.max
import kotlin.math.min

/**
 * Sfuma / QianYing style AI Composition Overlay:
 * - Multi-scheme ghost framing preview & rule-of-thirds markers
 * - Translucent pose silhouette overlay
 * - Horizon / overhead reticle & real-time aesthetic score pill
 * - Zero compose / zero overhead when OFF.
 */
@Composable
fun CompositionOverlay(
  state: CompositionUiState,
  modifier: Modifier = Modifier,
) {
  if (!state.isEnabled) return
  val subject = state.primarySubject
  val tilt = state.tilt

  Box(modifier = modifier.fillMaxSize().testTag("composition_overlay")) {
    PoseTemplateCanvas(
      pose = state.activePose,
      isMirrored = state.isPoseMirrored,
      anchorRect = state.targetBox,
      modifier = Modifier.fillMaxSize(),
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
      val fw = (subject?.frameDimensions?.width ?: 480).coerceAtLeast(1).toFloat()
      val fh = (subject?.frameDimensions?.height ?: 640).coerceAtLeast(1).toFloat()
      val scale = max(size.width / fw, size.height / fh)
      val scaledW = fw * scale; val scaledH = fh * scale
      val ox = (size.width - scaledW) * 0.5f; val oy = (size.height - scaledH) * 0.5f
      fun pt(nx: Float, ny: Float) = Offset(ox + nx * scaledW, oy + ny * scaledH)

      listOf(0.333f to 0.333f, 0.667f to 0.333f, 0.333f to 0.667f, 0.667f to 0.667f).forEach { (px, py) ->
        val p = pt(px, py)
        val isTgt = abs(px - state.targetPoint.first) < 0.05f && abs(py - state.targetPoint.second) < 0.05f
        val c = if (isTgt) (if (state.isOptimalReady) CameraSuccess else CameraAmber) else Color.White.copy(alpha = 0.42f)
        drawCircle(c, if (isTgt) 5.dp.toPx() else 2.8.dp.toPx(), p)
        if (isTgt) drawCircle(c.copy(alpha = 0.45f), 11.dp.toPx(), p, style = Stroke(1.3.dp.toPx()))
      }

      // Active composition plan ghost target frame (Sfuma AI scheme preview)
      state.targetBox?.let { tb ->
        val tTl = pt(tb.left, tb.top)
        val tBr = pt(tb.right, tb.bottom)
        val ghostColor = if (state.isOptimalReady) CameraSuccess.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.32f)
        drawRoundRect(
          color = ghostColor,
          topLeft = tTl,
          size = Size((tBr.x - tTl.x).coerceAtLeast(24f), (tBr.y - tTl.y).coerceAtLeast(24f)),
          cornerRadius = CornerRadius(14.dp.toPx()),
          style = Stroke(width = 1.25.dp.toPx(), pathEffect = DASH),
        )
      }

      subject?.let { subj ->
        val tl = pt(subj.box.left, subj.box.top)
        val br = pt(subj.box.right, subj.box.bottom)
        val c = when {
          state.isOptimalReady -> CameraSuccess
          subj.scene == CompositionSceneType.PET -> Color(0xFF38BDF8)
          subj.scene == CompositionSceneType.ARCHITECTURE -> Color(0xFFA78BFA)
          else -> CameraAmber
        }
        drawSceneSubjectFrame(tl, br, subj.scene, c)
        if (!state.isOptimalReady) {
          drawLine(c.copy(alpha = 0.55f), pt(subj.box.centerX, subj.box.centerY), pt(state.targetPoint.first, state.targetPoint.second), 1.3.dp.toPx(), pathEffect = DASH)
        }
      }

      val center = Offset(size.width * 0.5f, size.height * 0.5f)
      val rc = if (tilt.isLeveled) CameraSuccess else Color.White.copy(alpha = 0.80f)
      if (tilt.mode == LevelMode.OVERHEAD) drawOverheadCrosshair(center, tilt.overheadOffsetX, tilt.overheadOffsetY, rc, tilt.isLeveled)
      else drawHorizonReticle(center, tilt.rollDegrees, rc, tilt.isLeveled)
    }

    val hintRes = state.hint.messageRes
    AnimatedVisibility(
      visible = true,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 86.dp),
    ) {
      Row(
        modifier = Modifier.clip(CircleShape).background(Color(0xAD101216))
          .border(0.75.dp, if (state.isOptimalReady) CameraSuccess.copy(alpha = 0.75f) else CameraGlassBorder, CircleShape)
          .padding(horizontal = 12.dp, vertical = 6.dp).testTag("composition_hint_pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
      ) {
        Icon(if (state.isOptimalReady) Icons.Rounded.CheckCircle else Icons.Rounded.AutoAwesome, null, tint = if (state.isOptimalReady) CameraSuccess else CameraAmber, modifier = Modifier.size(14.dp))
        subject?.let {
          Text(stringResource(it.scene.labelRes), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = CameraAmber)
        }
        if (hintRes != null) {
          if (subject != null) Text("·", style = MaterialTheme.typography.labelSmall, color = CameraTextPrimary.copy(alpha = 0.55f))
          Text(stringResource(hintRes), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, color = if (state.isOptimalReady) CameraSuccess else CameraTextPrimary)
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
    }
  }
}

/**
 * Compact bottom dock rendered above the lens bar when AI Composition is enabled:
 * - Selectable multi-scheme composition plans
 * - Translucent pose selector toggle & horizontal strip
 * - Real-time voice coach toggle
 */
@Composable
fun CompositionControlStrip(
  state: CompositionUiState,
  onSelectScheme: (CompositionScheme) -> Unit,
  onTogglePoseSelector: () -> Unit,
  onSelectPose: (PoseTemplate) -> Unit,
  onTogglePoseMirror: () -> Unit,
  onToggleVoice: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (!state.isEnabled) return
  val haptic = LocalHapticFeedback.current

  Column(
    modifier = modifier.widthIn(max = 600.dp).padding(horizontal = 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    AnimatedVisibility(visible = state.isPoseSelectorOpen, enter = fadeIn(), exit = fadeOut()) {
      Row(
        modifier = Modifier.clip(CircleShape).background(Color(0xBD101216))
          .border(0.6.dp, CameraGlassBorder, CircleShape)
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 8.dp, vertical = 5.dp)
          .testTag("pose_template_strip"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        PoseTemplate.entries.forEach { pose ->
          val active = state.activePose == pose
          Box(
            modifier = Modifier.clip(CircleShape)
              .background(if (active) CameraAmber else Color(0x44FFFFFF).copy(alpha = 0.08f))
              .clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelectPose(pose) }
              .padding(horizontal = 10.dp, vertical = 5.dp)
              .testTag("pose_chip_${pose.name}"),
          ) {
            Text(
              stringResource(pose.labelRes),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
              color = if (active) CameraBlack else CameraTextPrimary,
            )
          }
        }
        if (state.activePose != PoseTemplate.NONE) {
          Row(
            modifier = Modifier.clip(CircleShape)
              .background(if (state.isPoseMirrored) CameraAmber.copy(alpha = 0.25f) else Color(0x22FFFFFF))
              .border(0.6.dp, if (state.isPoseMirrored) CameraAmber else CameraGlassBorder, CircleShape)
              .clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onTogglePoseMirror() }
              .padding(horizontal = 8.dp, vertical = 5.dp)
              .testTag("pose_flip_button"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Icon(Icons.Rounded.Flip, stringResource(R.string.comp_pose_flip), tint = CameraAmber, modifier = Modifier.size(13.dp))
            Text(stringResource(R.string.comp_pose_flip), style = MaterialTheme.typography.labelSmall, color = CameraAmber)
          }
        }
      }
    }

    Row(
      modifier = Modifier.clip(CircleShape).background(Color(0xA6101216))
        .border(0.6.dp, CameraGlassBorder, CircleShape)
        .padding(horizontal = 6.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Row(
        modifier = Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val autoActive = state.selectedScheme == CompositionScheme.AUTO_SMART
        SchemeChip(
          scheme = CompositionScheme.AUTO_SMART,
          selected = autoActive,
          isRecommended = false,
          onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelectScheme(CompositionScheme.AUTO_SMART) },
        )
        state.availablePlans.forEach { plan ->
          val selected = state.selectedScheme == plan.scheme
          SchemeChip(
            scheme = plan.scheme,
            selected = selected,
            isRecommended = plan.isRecommended,
            onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelectScheme(plan.scheme) },
          )
        }
      }

      val poseActive = state.activePose != PoseTemplate.NONE || state.isPoseSelectorOpen
      Row(
        modifier = Modifier.clip(CircleShape)
          .background(if (poseActive) CameraAmber.copy(alpha = 0.22f) else Color(0x18FFFFFF))
          .border(0.6.dp, if (poseActive) CameraAmber else CameraGlassBorder, CircleShape)
          .clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onTogglePoseSelector() }
          .padding(horizontal = 8.dp, vertical = 5.dp)
          .testTag("pose_toggle_button"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Icon(Icons.Rounded.AccessibilityNew, stringResource(R.string.cd_toggle_pose_guide), tint = if (poseActive) CameraAmber else CameraTextPrimary, modifier = Modifier.size(14.dp))
        Text(stringResource(R.string.comp_pose_title), style = MaterialTheme.typography.labelSmall, color = if (poseActive) CameraAmber else CameraTextPrimary)
      }

      Box(
        modifier = Modifier.size(30.dp).clip(CircleShape)
          .background(if (state.isVoiceEnabled) CameraAmber else Color(0x18FFFFFF))
          .border(0.6.dp, if (state.isVoiceEnabled) CameraAmber else CameraGlassBorder, CircleShape)
          .clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onToggleVoice() }
          .testTag("voice_coach_toggle_button"),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          if (state.isVoiceEnabled) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
          stringResource(R.string.cd_toggle_voice_coach),
          tint = if (state.isVoiceEnabled) CameraBlack else CameraTextSecondary,
          modifier = Modifier.size(15.dp),
        )
      }
    }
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
      .padding(horizontal = 8.dp, vertical = 5.dp)
      .testTag("scheme_chip_${scheme.name}"),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    PlanWireframeIcon(scheme = scheme, tint = if (selected) CameraBlack else CameraTextPrimary, modifier = Modifier.size(14.dp, 12.dp))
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

private val DASH = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))

private fun DrawScope.drawSceneSubjectFrame(tl: Offset, br: Offset, scene: CompositionSceneType, color: Color) {
  val w = (br.x - tl.x).coerceAtLeast(24f); val h = (br.y - tl.y).coerceAtLeast(24f)
  val c = min(w, h) * 0.22f; val sw = 2.dp.toPx()
  drawLine(color, tl, Offset(tl.x + c, tl.y), sw); drawLine(color, tl, Offset(tl.x, tl.y + c), sw)
  drawLine(color, Offset(br.x, tl.y), Offset(br.x - c, tl.y), sw); drawLine(color, Offset(br.x, tl.y), Offset(br.x, tl.y + c), sw)
  drawLine(color, Offset(tl.x, br.y), Offset(tl.x + c, br.y), sw); drawLine(color, Offset(tl.x, br.y), Offset(tl.x, br.y - c), sw)
  drawLine(color, br, Offset(br.x - c, br.y), sw); drawLine(color, br, Offset(br.x, br.y - c), sw)

  when (scene) {
    CompositionSceneType.PORTRAIT -> drawLine(color.copy(alpha = 0.45f), Offset(tl.x + w * 0.2f, tl.y + h * 0.28f), Offset(br.x - w * 0.2f, tl.y + h * 0.28f), 1.dp.toPx())
    CompositionSceneType.PET -> drawCircle(color.copy(alpha = 0.55f), 4.dp.toPx(), Offset((tl.x + br.x) * 0.5f, (tl.y + br.y) * 0.5f), style = Stroke(1.3.dp.toPx()))
    CompositionSceneType.ARCHITECTURE -> drawLine(color.copy(alpha = 0.42f), Offset((tl.x + br.x) * 0.5f, tl.y), Offset((tl.x + br.x) * 0.5f, br.y), 1.dp.toPx(), pathEffect = DASH)
    CompositionSceneType.GENERAL -> Unit
  }
}

private fun DrawScope.drawHorizonReticle(center: Offset, roll: Float, color: Color, leveled: Boolean) {
  val span = 34.dp.toPx(); val gap = 10.dp.toPx(); val sw = if (leveled) 2.2.dp.toPx() else 1.5.dp.toPx()
  drawLine(color.copy(alpha = 0.42f), Offset(center.x - span - 10.dp.toPx(), center.y), Offset(center.x - span - 2.dp.toPx(), center.y), 1.3.dp.toPx())
  drawLine(color.copy(alpha = 0.42f), Offset(center.x + span + 2.dp.toPx(), center.y), Offset(center.x + span + 10.dp.toPx(), center.y), 1.3.dp.toPx())
  rotate(degrees = -roll, pivot = center) {
    drawLine(color, Offset(center.x - span, center.y), Offset(center.x - gap, center.y), sw)
    drawLine(color, Offset(center.x + gap, center.y), Offset(center.x + span, center.y), sw)
    drawCircle(color, if (leveled) 3.dp.toPx() else 2.2.dp.toPx(), center)
  }
}

private fun DrawScope.drawOverheadCrosshair(center: Offset, ox: Float, oy: Float, color: Color, leveled: Boolean) {
  val maxTravel = 44.dp.toPx(); val cross = 11.dp.toPx(); val sw = if (leveled) 2.2.dp.toPx() else 1.5.dp.toPx()
  drawCircle(color.copy(alpha = 0.55f), 16.dp.toPx(), center, style = Stroke(1.3.dp.toPx()))
  drawLine(color.copy(alpha = 0.55f), Offset(center.x - cross, center.y), Offset(center.x + cross, center.y), 1.1.dp.toPx())
  drawLine(color.copy(alpha = 0.55f), Offset(center.x, center.y - cross), Offset(center.x, center.y + cross), 1.1.dp.toPx())
  val bubble = Offset(center.x + (ox * 160f).coerceIn(-maxTravel, maxTravel), center.y - (oy * 160f).coerceIn(-maxTravel, maxTravel))
  drawCircle(color, 9.dp.toPx(), bubble, style = Stroke(sw))
  if (leveled) drawCircle(color.copy(alpha = 0.35f), 15.dp.toPx(), center)
}
